package proov.domain.auth.repository

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import proov.domain.auth.entity.LoginChallenge
import proov.domain.user.enums.SocialProvider
import java.time.Instant

interface LoginChallengeRepository : JpaRepository<LoginChallenge, String>, LoginChallengeRepositoryCustom {
    fun findByLoginTokenHashAndProvider(
        loginTokenHash: String,
        provider: SocialProvider,
    ): LoginChallenge?

    // 검증 중 만료되거나 다른 요청이 먼저 사용한 경우까지 원자적으로 거절한다.
    @Modifying(clearAutomatically = true)
    @Query(
        """
            update LoginChallenge challenge
            set challenge.usedAt = :now, challenge.updatedAt = :now
            where challenge.id = :challengeId
              and challenge.usedAt is null
              and challenge.expiresAt > :now
        """,
    )
    fun consumeIfAvailable(
        challengeId: String,
        now: Instant,
    ): Int
}
