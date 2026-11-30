package proov.domain.auth.facade

import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Component
import proov.domain.auth.client.AppleOAuthClient
import proov.domain.auth.component.SocialUnlinkProcessor
import proov.domain.auth.dto.RefreshResult
import proov.domain.auth.dto.SignupIdentity
import proov.domain.auth.dto.command.LoginCommand
import proov.domain.auth.dto.response.LoginResponse
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.oidc.SocialTokenVerifier
import proov.domain.auth.service.AuthService
import proov.domain.auth.store.LoginChallengeStore
import proov.domain.auth.store.SignupTokenStore
import proov.domain.auth.token.OpaqueTokens
import proov.domain.user.dto.response.WithdrawalResponse
import proov.domain.user.enums.SocialProvider
import proov.domain.user.enums.WithdrawalReason
import proov.domain.user.model.Nickname
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

/** 느린 OIDC·Redis 호출이 DB 커넥션을 점유하지 않도록 트랜잭션 밖에서 조합한다. */
@Component
class AuthFacade(
    private val socialTokenVerifier: SocialTokenVerifier,
    private val signupTokenStore: SignupTokenStore,
    private val authService: AuthService,
    private val challengeStore: LoginChallengeStore,
    private val appleClient: AppleOAuthClient,
    private val unlinkProcessor: SocialUnlinkProcessor,
) {
    fun login(
        command: LoginCommand,
    ): LoginResponse {
        // 서버가 발급한 시도와 ID 토큰을 묶고, 검증이 끝난 시도는 한 번만 소비한다.
        val challenge = challengeStore.find(command.loginToken, command.provider)
        val verifiedIdentity = socialTokenVerifier.verify(command.provider, command.idToken, challenge.nonce)
        challengeStore.consume(command.loginToken, challenge)
        val appleCredential = if (command.provider == SocialProvider.APPLE) {
            val authorizationCode = command.authorizationCode?.takeIf { it.isNotBlank() }
                ?: throw CustomException(ErrorCode.INVALID_INPUT)
            appleClient.exchange(authorizationCode, verifiedIdentity, challenge.nonce)
        } else null
        val identity = SignupIdentity(command.provider, verifiedIdentity.socialId, appleCredential)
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

    fun withdraw(
        userId: String,
        reason: WithdrawalReason,
        detail: String?,
    ): WithdrawalResponse {
        // 삭제와 작업 저장을 먼저 커밋한다. 외부 장애 때문에 계정 삭제가 되돌아가지 않게 한다.
        val result = authService.withdraw(userId, reason, detail)
        val taskIds = result.unlinkTaskIds
        val status = when {
            result.manualRevocationRequired -> "MANUAL_REQUIRED"
            taskIds.isEmpty() -> "NOT_REQUIRED"
            else -> {
                // 응답 지연을 제한하려고 한 건만 즉시 시도하고 나머지는 저장된 작업으로 처리한다.
                val firstCompleted = unlinkProcessor.process(taskIds.first())
                if (taskIds.size == 1 && firstCompleted) "COMPLETED" else "PENDING"
            }
        }
        return WithdrawalResponse.of(status)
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
