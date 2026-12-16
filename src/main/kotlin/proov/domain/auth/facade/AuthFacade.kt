package proov.domain.auth.facade

import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Component
import proov.domain.auth.dto.TokenRefreshResult
import proov.domain.auth.dto.command.LoginCommand
import proov.domain.auth.dto.command.SignUpCommand
import proov.domain.auth.dto.response.LoginResponse
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.oidc.SocialTokenVerifier
import proov.domain.auth.service.AuthService
import proov.domain.auth.service.RefreshTokenService
import proov.domain.user.entity.User
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock

// 외부 공개키 조회가 DB 커넥션을 점유하지 않도록 소셜 검증을 트랜잭션 밖에서 끝낸다.
@Component
class AuthFacade(
    private val socialTokenVerifier: SocialTokenVerifier,
    private val authService: AuthService,
    private val refreshTokenService: RefreshTokenService,
    private val clock: Clock,
) {
    fun login(
        command: LoginCommand,
    ): LoginResponse {
        // 서명과 클레임을 검증한 소셜 계정으로만 회원을 조회한다.
        val verifiedSocialAccount = socialTokenVerifier.verify(command.provider, command.idToken)

        // 회원이 없으면 앱에 프로필 입력이 필요하다고 알리고, 임시 회원이나 가입 토큰은 만들지 않는다.
        val tokenResponse = authService.login(verifiedSocialAccount)
        if (tokenResponse != null) {
            return LoginResponse.from(tokenResponse)
        }

        return LoginResponse.signUpRequired()
    }

    fun signUp(
        command: SignUpCommand,
    ): TokenResponse {
        // 앱이 보낸 소셜 ID를 믿지 않고, 회원가입 요청의 ID 토큰을 서버에서 다시 검증한다.
        val verifiedSocialAccount = socialTokenVerifier.verify(command.provider, command.idToken)

        return try {
            authService.signUp(verifiedSocialAccount, command.nickname, command.timeZone)
        } catch (exception: DataIntegrityViolationException) {
            throwRegistrationConflict(exception)
        }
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
}
