package proov.domain.auth.facade

import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Component
import proov.domain.auth.dto.RefreshResult
import proov.domain.auth.dto.SignupIdentity
import proov.domain.auth.dto.command.LoginCommand
import proov.domain.auth.dto.response.LoginResponse
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.oidc.SocialTokenVerifier
import proov.domain.auth.service.AuthService
import proov.domain.auth.store.SignupTokenStore
import proov.domain.auth.token.OpaqueTokens
import proov.domain.user.model.Nickname
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

/** 느린 OIDC·Redis 호출이 DB 커넥션을 점유하지 않도록 트랜잭션 밖에서 조합한다. */
@Component
class AuthFacade(
    private val socialTokenVerifier: SocialTokenVerifier,
    private val signupTokenStore: SignupTokenStore,
    private val authService: AuthService,
) {
    fun login(
        command: LoginCommand,
    ): LoginResponse {
        // 제공자가 검증한 신원만 가입 여부 확인과 임시 저장소에 전달한다.
        val socialId = socialTokenVerifier.verify(command.provider, command.idToken)
        val identity = SignupIdentity(command.provider, socialId)
        val tokens = authService.login(identity)
        if (tokens != null) return LoginResponse.signedIn(tokens)
        return LoginResponse.signupRequired(signupTokenStore.issue(identity))
    }

    fun signup(
        signupToken: String,
        nickname: String,
    ): TokenResponse {
        // 먼저 지우지 않으므로 입력 오류·DB 롤백 후에도 남은 TTL 안에서 재시도할 수 있다.
        val identity = signupTokenStore.find(signupToken)
        val validatedNickname = Nickname.of(nickname)
        val tokens = try {
            authService.signup(identity, validatedNickname, OpaqueTokens.hash(signupToken))
        } catch (exception: DataIntegrityViolationException) {
            throwRegistrationConflict(exception)
        }
        // 커밋 후 정리하며 DB 토큰 해시 제약으로 정리 실패 이후의 재사용도 차단한다.
        signupTokenStore.removeAfterSignup(signupToken)
        return tokens
    }

    fun refresh(
        refreshToken: String,
    ): TokenResponse {
        // 세션 폐기를 커밋한 뒤 오류를 던져 보안 처리가 롤백되지 않게 한다.
        return when (val refreshResult = authService.refresh(refreshToken)) {
            is RefreshResult.Issued -> refreshResult.tokens
            RefreshResult.Invalid -> throw CustomException(ErrorCode.REFRESH_TOKEN_INVALID)
            RefreshResult.Race -> throw CustomException(ErrorCode.REFRESH_TOKEN_RACE)
            RefreshResult.Reused -> throw CustomException(ErrorCode.REFRESH_TOKEN_REUSED)
        }
    }

    private fun throwRegistrationConflict(
        exception: DataIntegrityViolationException,
    ): Nothing {
        val constraintName = generateSequence<Throwable>(exception) { it.cause }
            .filterIsInstance<ConstraintViolationException>().firstOrNull()?.constraintName
        val errorCode = when (constraintName) {
            "uk_users_nickname" -> ErrorCode.NICKNAME_TAKEN
            "uk_users_social_account", "uk_users_signup_token" -> ErrorCode.ALREADY_SIGNED_UP
            else -> throw exception
        }
        throw CustomException(errorCode, cause = exception)
    }
}
