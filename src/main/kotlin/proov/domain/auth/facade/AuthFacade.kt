package proov.domain.auth.facade

import org.hibernate.exception.ConstraintViolationException
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Component
import proov.domain.auth.client.AppleOAuthClient
import proov.domain.auth.dto.SignUpIdentity
import proov.domain.auth.dto.TokenRefreshResult
import proov.domain.auth.dto.command.LoginCommand
import proov.domain.auth.dto.command.LoginStartCommand
import proov.domain.auth.dto.command.SignUpCommand
import proov.domain.auth.dto.response.LoginResponse
import proov.domain.auth.dto.response.LoginStartResponse
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.oidc.SocialTokenVerifier
import proov.domain.auth.service.AuthService
import proov.domain.auth.service.LoginChallengeService
import proov.domain.auth.service.RefreshTokenService
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock

// 외부 공개키와 Apple 코드 교환은 DB 트랜잭션 밖에서 끝낸다.
@Component
class AuthFacade(
    private val socialTokenVerifier: SocialTokenVerifier,
    private val authService: AuthService,
    private val appleClient: AppleOAuthClient,
    private val loginChallengeService: LoginChallengeService,
    private val refreshTokenService: RefreshTokenService,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun startLogin(
        command: LoginStartCommand,
    ): LoginStartResponse {
        return loginChallengeService.issue(command)
    }

    fun login(
        command: LoginCommand,
    ): LoginResponse {
        // 소셜 신원을 먼저 검증하고, 프로필을 완료한 회원이 있을 때만 로그인 토큰을 발급한다.
        val challenge = loginChallengeService.findAvailable(command.provider, command.loginToken)
        val verifiedSocialAccount = socialTokenVerifier.verify(command.provider, command.idToken, challenge.nonceHash)

        // 검증 중 시도가 만료됐는지도 확인한다. 신규 계정은 같은 시도를 회원가입 때 완료한다.
        loginChallengeService.findAvailable(command.provider, command.loginToken)
        val pendingIdentity = SignUpIdentity.of(command.provider, verifiedSocialAccount.socialId)
        if (!authService.isRegistered(pendingIdentity)) {
            log.atInfo()
                .addKeyValue("event.action", "auth.login")
                .addKeyValue("provider", command.provider.name)
                .addKeyValue("event.outcome", "signup_required")
                .log("프로필 입력 대기")
            return LoginResponse.signUpRequired()
        }

        // 회원 행을 잠그기 전에 시도 소비를 커밋해 발급 실패 뒤에도 재사용을 막는다.
        loginChallengeService.consume(challenge.id)
        val appleCredential = if (command.provider == SocialProvider.APPLE) {
            val authorizationCode = command.authorizationCode?.takeIf { it.isNotBlank() }
                ?: throw CustomException(ErrorCode.INVALID_INPUT)
            appleClient.exchange(authorizationCode, verifiedSocialAccount)
        } else {
            null
        }
        val identity = SignUpIdentity.of(command.provider, verifiedSocialAccount.socialId, appleCredential)
        val tokens = authService.login(identity)
        log.atInfo()
            .addKeyValue("event.action", "auth.login")
            .addKeyValue("provider", command.provider.name)
            .addKeyValue("event.outcome", "success")
            .log("소셜 로그인 완료")

        return LoginResponse.from(tokens)
    }

    fun signUp(
        command: SignUpCommand,
    ): TokenResponse {
        // 앱이 보낸 소셜 ID를 믿지 않고, 회원가입 요청의 ID 토큰을 서버에서 다시 검증한다.
        val challenge = loginChallengeService.findAvailable(command.provider, command.loginToken)
        val verifiedSocialAccount = socialTokenVerifier.verify(command.provider, command.idToken, challenge.nonceHash)

        val appleCredential = if (command.provider == SocialProvider.APPLE) {
            authService.validateAppleSignUp(
                SignUpIdentity.of(command.provider, verifiedSocialAccount.socialId),
                command.nickname,
            )
            appleClient.exchange(
                requireNotNull(command.authorizationCode),
                verifiedSocialAccount,
            )
        } else {
            null
        }
        val identity = SignUpIdentity.of(command.provider, verifiedSocialAccount.socialId, appleCredential)

        val tokens = try {
            authService.signUp(identity, command.nickname, challenge.id)
        } catch (exception: DataIntegrityViolationException) {
            throwRegistrationConflict(exception)
        }

        // 서비스 호출이 반환된 뒤이므로 회원 저장이 커밋된 결과만 기록한다. 토큰과 계정 식별자는 남기지 않는다.
        log.atInfo()
            .addKeyValue("event.action", "auth.signup")
            .addKeyValue("provider", identity.provider.name)
            .addKeyValue("event.outcome", "success")
            .log("회원가입 완료")

        return tokens
    }

    fun refresh(
        refreshToken: String,
    ): TokenResponse {
        val refreshResult = refreshTokenService.refresh(
            refreshToken,
            requestReceivedAt = clock.instant(),
        )

        // 서비스가 세션 폐기를 커밋한 다음 재사용 오류를 던져야 폐기가 롤백되지 않는다.
        val tokens = when (refreshResult) {
            is TokenRefreshResult.Issued -> refreshResult.tokens
            TokenRefreshResult.InvalidToken -> throw CustomException(ErrorCode.REFRESH_TOKEN_INVALID)
            TokenRefreshResult.DuplicateRequest -> throw CustomException(ErrorCode.REFRESH_TOKEN_RACE)
            TokenRefreshResult.ReuseDetected -> throw CustomException(ErrorCode.REFRESH_TOKEN_REUSED)
        }

        log.atInfo()
            .addKeyValue("event.action", "auth.refresh")
            .addKeyValue("event.outcome", "success")
            .log("로그인 토큰 갱신")

        return tokens
    }

    fun logout(
        refreshToken: String,
    ) {
        refreshTokenService.logout(refreshToken)
        log.atInfo()
            .addKeyValue("event.action", "auth.logout")
            .addKeyValue("event.outcome", "success")
            .log("로그아웃 요청 처리 완료")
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
}
