package proov.domain.auth.facade

import org.springframework.stereotype.Component
import proov.domain.auth.dto.TokenRefreshResult
import proov.domain.auth.dto.command.LoginCommand
import proov.domain.auth.dto.command.LoginStartCommand
import proov.domain.auth.dto.response.LoginResponse
import proov.domain.auth.dto.response.LoginStartResponse
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.oidc.SocialTokenVerifier
import proov.domain.auth.service.AuthService
import proov.domain.auth.service.LoginAttemptService
import proov.domain.auth.service.RefreshTokenService
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock

// 외부 공개키 조회가 DB 커넥션을 점유하지 않도록 소셜 검증을 트랜잭션 밖에서 끝낸다.
// 그래서 이 파사드에는 트랜잭션을 걸지 않고, 검증 앞뒤의 DB 작업은 각 서비스가 짧은 트랜잭션으로 처리한다.
@Component
class AuthFacade(
    private val socialTokenVerifier: SocialTokenVerifier,
    private val authService: AuthService,
    private val loginAttemptService: LoginAttemptService,
    private val refreshTokenService: RefreshTokenService,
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
        val tokenResponse = authService.login(verifiedSocialAccount)

        return LoginResponse.from(tokenResponse)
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
}
