package proov.domain.auth.facade

import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Component
import proov.domain.auth.client.AppleOAuthClient
import proov.domain.auth.component.SocialUnlinkProcessor
import proov.domain.auth.dto.AppleCredential
import proov.domain.auth.dto.TokenRefreshResult
import proov.domain.auth.dto.VerifiedSocialAccount
import proov.domain.auth.dto.command.LoginCommand
import proov.domain.auth.dto.command.LoginStartCommand
import proov.domain.auth.dto.command.SignUpCommand
import proov.domain.auth.dto.command.WithdrawalCommand
import proov.domain.auth.dto.response.LoginResponse
import proov.domain.auth.dto.response.LoginStartResponse
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.dto.response.WithdrawalResponse
import proov.domain.auth.enums.RevocationStatus
import proov.domain.auth.oidc.SocialTokenVerifier
import proov.domain.auth.service.AuthService
import proov.domain.auth.service.LoginAttemptService
import proov.domain.auth.service.RefreshTokenService
import proov.domain.auth.service.WithdrawalService
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock
import java.time.temporal.ChronoUnit

// 외부 공개키 조회가 DB 커넥션을 점유하지 않도록 소셜 검증을 트랜잭션 밖에서 끝낸다.
// 그래서 이 파사드에는 트랜잭션을 걸지 않고, 검증 앞뒤의 DB 작업은 각 서비스가 짧은 트랜잭션으로 처리한다.
@Component
class AuthFacade(
    private val socialTokenVerifier: SocialTokenVerifier,
    private val appleOAuthClient: AppleOAuthClient,
    private val authService: AuthService,
    private val loginAttemptService: LoginAttemptService,
    private val refreshTokenService: RefreshTokenService,
    private val withdrawalService: WithdrawalService,
    private val socialUnlinkProcessor: SocialUnlinkProcessor,
    private val clock: Clock,
) {
    fun startLogin(
        command: LoginStartCommand,
    ): LoginStartResponse {
        // 소셜 로그인 화면을 열기 전에 호출하는 공개 API라 회원을 확인하지 않고 일회용 로그인 시도만 발급한다.
        return loginAttemptService.issue(command)
    }

    fun login(
        command: LoginCommand,
    ): LoginResponse {
        // 외부 검증을 시작하기 전에, 서버가 발급했고 아직 쓸 수 있는 로그인 시도인지 확인한다.
        val loginAttempt = loginAttemptService.getAvailableAttempt(command.provider, command.loginToken)

        // 서명과 클레임을 검증하고, ID 토큰의 nonce가 이 로그인 시도에 발급한 값인지 대조한다.
        val verifiedSocialAccount = socialTokenVerifier.verify(
            command.provider,
            command.idToken,
            loginAttempt.nonceHash,
        )

        // 공개키 조회를 기다리는 사이 시도가 만료됐을 수 있어 다시 확인한다. 만료된 시도로는 프로필 입력도 안내하지 않는다.
        loginAttemptService.getAvailableAttempt(command.provider, command.loginToken)

        // 회원이 없으면 앱에 프로필 입력이 필요하다고 알리고, 임시 회원이나 가입 토큰은 만들지 않는다.
        // 로그인 시도는 사용 처리하지 않고 남겨, 앱이 회원가입 요청에 같은 값을 다시 보내게 한다.
        if (!authService.isRegistered(verifiedSocialAccount)) {
            return LoginResponse.signUpRequired()
        }

        // 기존 회원은 사용 처리를 먼저 커밋한 뒤 토큰을 발급한다. 발급이 실패해도 같은 로그인 요청을 다시 쓸 수 없다.
        loginAttemptService.consume(loginAttempt.id)

        // Apple은 인가 코드를 재발급 토큰으로 교환한다. 외부 호출이므로 회원 행을 잠그는 트랜잭션을 열기 전에 끝낸다.
        val appleCredential = exchangeAppleCredential(
            command.provider,
            command.authorizationCode,
            verifiedSocialAccount,
        )
        val tokenResponse = authService.login(verifiedSocialAccount, appleCredential)

        return LoginResponse.from(tokenResponse)
    }

    fun signUp(
        command: SignUpCommand,
    ): TokenResponse {
        // 로그인 API에 보낸 로그인 시도를 다시 받는다. 미가입 계정의 시도는 로그인에서 사용 처리하지 않아 아직 쓸 수 있다.
        val loginAttempt = loginAttemptService.getAvailableAttempt(command.provider, command.loginToken)

        // 앱이 보낸 소셜 ID를 믿지 않고, 회원가입 요청의 ID 토큰과 nonce를 서버에서 다시 검증한다.
        val verifiedSocialAccount = socialTokenVerifier.verify(
            command.provider,
            command.idToken,
            loginAttempt.nonceHash,
        )

        // Apple 인가 코드는 한 번만 교환할 수 있다. 가입이 거절될 조건을 먼저 확인한 뒤 트랜잭션 밖에서 교환한다.
        if (command.provider == SocialProvider.APPLE) {
            authService.validateAppleSignUp(verifiedSocialAccount, command.nickname)
        }
        val appleCredential = exchangeAppleCredential(
            command.provider,
            command.authorizationCode,
            verifiedSocialAccount,
        )

        // 로그인 시도의 사용 처리와 회원 저장은 서비스의 한 트랜잭션에서 함께 커밋하거나 롤백한다.
        return try {
            authService.signUp(verifiedSocialAccount, command.nickname, loginAttempt.id, appleCredential)
        } catch (exception: DataIntegrityViolationException) {
            throwRegistrationConflict(exception)
        }
    }

    fun withdraw(
        userId: String,
        command: WithdrawalCommand,
    ): WithdrawalResponse {
        // 회원 삭제와 세션 폐기, 연결 해제 작업 저장을 서비스의 한 트랜잭션으로 먼저 커밋한다.
        // 이 요청에서 저장하는 시각은 여기서 한 번만 읽어 넘긴다.
        val withdrawnAt = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val withdrawalResult = withdrawalService.withdraw(userId, command, withdrawnAt)

        // 커밋 뒤 트랜잭션 밖에서 소셜 연결 해제를 한 번 시도한다. 제공자 장애로 실패해도 탈퇴는 유지되고 작업이 남아 재시도된다.
        val revocationStatus = when {
            // 저장한 Apple 재발급 토큰이 없어 서버가 해제할 수 없다. 회원이 직접 해제하도록 안내 주소를 함께 준다.
            withdrawalResult.isManualRevocationRequired -> RevocationStatus.MANUAL_REQUIRED

            // Google처럼 서버가 해제할 연결이 없는 경우다.
            withdrawalResult.unlinkTaskIds.isEmpty() -> RevocationStatus.NOT_REQUIRED

            else -> socialUnlinkProcessor.processAfterWithdrawal(withdrawalResult.unlinkTaskIds)
        }
        val revocationUrl = if (withdrawalResult.isManualRevocationRequired) {
            APPLE_MANUAL_REVOCATION_URL
        } else {
            null
        }

        return WithdrawalResponse.of(revocationStatus, revocationUrl)
    }

    fun refresh(
        refreshToken: String,
    ): TokenResponse {
        val refreshResult = refreshTokenService.refresh(
            refreshToken,
            requestReceivedAt = clock.instant(),
        )

        // 서비스가 세션 폐기를 커밋한 다음 재사용 오류를 던져야 폐기가 롤백되지 않는다.
        return when (refreshResult) {
            is TokenRefreshResult.Issued -> refreshResult.tokens
            TokenRefreshResult.InvalidToken -> throw CustomException(ErrorCode.REFRESH_TOKEN_INVALID)
            TokenRefreshResult.DuplicateRequest -> throw CustomException(ErrorCode.REFRESH_TOKEN_RACE)
            TokenRefreshResult.ReuseDetected -> throw CustomException(ErrorCode.REFRESH_TOKEN_REUSED)
        }
    }

    fun logout(
        refreshToken: String,
    ) {
        refreshTokenService.logout(refreshToken)
    }

    // 동시 가입은 사전 조회를 통과할 수 있어 DB 제약이 최종 거절한다.
    // 서비스 트랜잭션이 롤백된 뒤 충돌 원인을 가입 오류로 바꿔 공통 예외 핸들러에 전달한다.
    private fun throwRegistrationConflict(
        exception: DataIntegrityViolationException,
    ): Nothing {
        val constraintName = generateSequence<Throwable>(exception) { it.cause }
            .filterIsInstance<ConstraintViolationException>()
            .firstOrNull()
            ?.constraintName

        // 알려진 가입 충돌만 구분한다. 그 밖의 DB 오류를 사용자 입력 문제로 숨기지 않는다.
        val errorCode = when (constraintName) {
            User.NICKNAME_UNIQUE_CONSTRAINT -> ErrorCode.NICKNAME_TAKEN
            User.SOCIAL_ACCOUNT_UNIQUE_CONSTRAINT -> ErrorCode.ALREADY_SIGNED_UP
            else -> throw exception
        }

        throw CustomException(
            errorCode,
            cause = exception,
        )
    }

    // Apple 로그인과 가입에서만 인가 코드를 교환한다. 다른 제공자는 서버가 보관할 재발급 토큰이 없다.
    private fun exchangeAppleCredential(
        provider: SocialProvider,
        authorizationCode: String?,
        verifiedSocialAccount: VerifiedSocialAccount,
    ): AppleCredential? {
        if (provider != SocialProvider.APPLE) {
            return null
        }

        // 요청 DTO가 Apple의 인가 코드를 필수로 확인한다. 다른 경로로 만든 커맨드에도 같은 조건을 지킨다.
        val appleAuthorizationCode = authorizationCode?.takeIf { it.isNotBlank() }
            ?: throw CustomException(ErrorCode.INVALID_INPUT)

        return appleOAuthClient.exchange(appleAuthorizationCode, verifiedSocialAccount)
    }

    companion object {
        // 저장한 재발급 토큰이 없는 Apple 계정은 회원이 Apple 계정 설정에서 직접 앱 연결을 끊어야 한다.
        private const val APPLE_MANUAL_REVOCATION_URL = "https://support.apple.com/102571"
    }
}
