package proov.domain.auth.repository

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import proov.domain.auth.entity.LoginChallenge
import proov.domain.user.enums.SocialProvider
import java.time.Instant

interface LoginChallengeRepository : JpaRepository<LoginChallenge, String> {
    fun findByLoginTokenHashAndProvider(
        loginTokenHash: String,
        provider: SocialProvider,
    ): LoginChallenge?

    // 검증 중 만료되거나 다른 요청이 먼저 사용한 경우까지 원자적으로 거절한다.
    @Modifying(clearAutomatically = true)
    @Query("update LoginChallenge challenge set challenge.usedAt = :now, challenge.updatedAt = :now where challenge.id = :challengeId and challenge.usedAt is null and challenge.expiresAt > :now")
    fun consumeIfAvailable(
        challengeId: String,
        now: Instant,
    ): Int

    // 한 번에 지울 양과 잠금 범위를 제한해 로그인 요청과 오래 경쟁하지 않도록 한다.
    @Modifying
    @Query(value = "delete from login_challenges where id in (select id from login_challenges where expires_at <= :now order by expires_at limit :batchSize for update skip locked)", nativeQuery = true)
    fun deleteExpiredBatch(
        now: Instant,
        batchSize: Int,
    ): Int
}
