package proov.domain.auth.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.auth.component.RandomTokenGenerator
import proov.domain.auth.dto.command.LoginStartCommand
import proov.domain.auth.dto.response.LoginStartResponse
import proov.domain.auth.entity.LoginChallenge
import proov.domain.auth.repository.LoginChallengeRepository
import proov.domain.user.enums.SocialProvider
import proov.global.config.LoginChallengeProperties
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock
import java.time.temporal.ChronoUnit

@Service
class LoginChallengeService(
    private val loginChallengeRepository: LoginChallengeRepository,
    private val properties: LoginChallengeProperties,
    private val clock: Clock,
) {
    @Transactional
    fun issue(
        command: LoginStartCommand,
    ): LoginStartResponse {
        // 앱에는 원문을 한 번만 주고 DB에는 비교용 해시만 남긴다.
        val loginToken = RandomTokenGenerator.generate()
        val nonce = RandomTokenGenerator.generate()
        // 응답과 PostgreSQL에 저장한 만료 시각을 같은 마이크로초로 맞춘다.
        val expiresAt = clock.instant().plus(properties.ttl).truncatedTo(ChronoUnit.MICROS)

        val challenge = LoginChallenge.create(
            provider = command.provider,
            loginTokenHash = RandomTokenGenerator.hash(loginToken),
            nonceHash = RandomTokenGenerator.hash(nonce),
            expiresAt = expiresAt,
        )
        loginChallengeRepository.save(challenge)

        return LoginStartResponse.from(loginToken, nonce, expiresAt)
    }

    @Transactional(readOnly = true)
    fun findAvailable(
        provider: SocialProvider,
        loginToken: String,
    ): LoginChallenge {
        val challenge = loginChallengeRepository.findByLoginTokenHashAndProvider(
            RandomTokenGenerator.hash(loginToken),
            provider,
        )
            ?: throw CustomException(ErrorCode.LOGIN_ATTEMPT_INVALID)
        // 외부 검증을 시작하기 전에 이미 사용했거나 만료된 시도는 거절한다.
        if (challenge.usedAt != null || !clock.instant().isBefore(challenge.expiresAt)) {
            throw CustomException(ErrorCode.LOGIN_ATTEMPT_INVALID)
        }

        return challenge
    }

    @Transactional
    fun consume(
        challengeId: String,
    ) {
        // 로그인은 여기서 커밋하고, 회원가입은 회원 저장 트랜잭션에 참여해 가입 실패 시 함께 롤백한다.
        if (loginChallengeRepository.consumeIfAvailable(
            challengeId,
            clock.instant().truncatedTo(ChronoUnit.MICROS),
        ) != 1
        ) {
            throw CustomException(ErrorCode.LOGIN_ATTEMPT_INVALID)
        }
    }

    @Transactional
    fun deleteExpired(): Int {
        return loginChallengeRepository.deleteExpiredBatch(
            clock.instant().truncatedTo(ChronoUnit.MICROS),
            CLEANUP_BATCH_SIZE,
        )
    }

    companion object {
        private const val CLEANUP_BATCH_SIZE = 1_000
    }
}
