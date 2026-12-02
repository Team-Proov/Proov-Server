package proov.domain.auth.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import proov.domain.auth.dto.command.LoginChallengeCommand
import proov.domain.auth.dto.response.LoginChallengeResponse
import proov.domain.auth.entity.LoginChallenge
import proov.domain.auth.oidc.LoginChallengeTokens
import proov.domain.auth.repository.LoginChallengeRepository
import proov.domain.user.enums.SocialProvider
import proov.global.config.LoginChallengeProperties
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock

@Service
class LoginChallengeService(
    private val repository: LoginChallengeRepository,
    private val properties: LoginChallengeProperties,
    private val clock: Clock,
) {
    @Transactional
    fun issue(
        command: LoginChallengeCommand,
    ): LoginChallengeResponse {
        val loginToken = LoginChallengeTokens.generate()
        val nonce = LoginChallengeTokens.generate()
        val expiresAt = clock.instant().plus(properties.ttl)

        repository.save(LoginChallenge.create(command.provider, LoginChallengeTokens.hash(loginToken), LoginChallengeTokens.hash(nonce), expiresAt))
        return LoginChallengeResponse.of(loginToken, nonce, expiresAt)
    }

    @Transactional(readOnly = true)
    fun findAvailable(
        provider: SocialProvider,
        loginToken: String,
    ): LoginChallenge {
        val challenge = repository.findByLoginTokenHashAndProvider(LoginChallengeTokens.hash(loginToken), provider)
            ?: throw CustomException(ErrorCode.LOGIN_ATTEMPT_INVALID)
        if (challenge.usedAt != null || !clock.instant().isBefore(challenge.expiresAt)) {
            throw CustomException(ErrorCode.LOGIN_ATTEMPT_INVALID)
        }
        return challenge
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun consume(
        challengeId: String,
    ) {
        // 로그인 후속 처리 실패로 롤백돼도 같은 시도가 다시 사용되지 않도록 별도로 커밋한다.
        if (repository.consumeIfAvailable(challengeId, clock.instant()) != 1) {
            throw CustomException(ErrorCode.LOGIN_ATTEMPT_INVALID)
        }
    }

    @Transactional
    fun deleteExpired(): Int {
        return repository.deleteExpiredBatch(clock.instant(), CLEANUP_BATCH_SIZE)
    }

    companion object {
        private const val CLEANUP_BATCH_SIZE = 1_000
    }
}
