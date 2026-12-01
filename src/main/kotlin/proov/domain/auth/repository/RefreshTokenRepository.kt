package proov.domain.auth.repository

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import proov.domain.auth.entity.RefreshToken
import java.time.Instant

interface RefreshTokenRepository : JpaRepository<RefreshToken, String> {
    // 잠금 전 엔티티 조회는 1차 캐시의 오래된 상태를 재사용할 수 있어 ID만 읽는다.
    @Query("select refreshToken.userId from RefreshToken refreshToken where refreshToken.tokenHash = :tokenHash")
    fun findUserIdByTokenHash(
        tokenHash: String,
    ): String?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select refreshToken from RefreshToken refreshToken where refreshToken.tokenHash = :tokenHash")
    fun findByTokenHashForUpdate(
        tokenHash: String,
    ): RefreshToken?

    @Modifying
    @Query("update RefreshToken refreshToken set refreshToken.revokedAt = :revokedAt where refreshToken.familyId = :familyId and refreshToken.userId = :userId and refreshToken.revokedAt is null")
    fun revokeFamily(
        familyId: String,
        userId: String,
        revokedAt: Instant,
    ): Int

    @Modifying
    @Query("update RefreshToken refreshToken set refreshToken.revokedAt = :revokedAt where refreshToken.userId = :userId and refreshToken.revokedAt is null")
    fun revokeAllByUserId(
        userId: String,
        revokedAt: Instant,
    ): Int

    // JWT 서명만 확인하면 로그아웃·탈퇴 직후에도 접근할 수 있으므로 활성 세션까지 확인한다.
    @Query(value = "select exists(select 1 from refresh_tokens token join users member on member.id = token.user_id where token.family_id = :familyId and token.user_id = :userId and member.deleted_at is null and token.used_at is null and token.revoked_at is null and token.expires_at > :now)", nativeQuery = true)
    fun isSessionActive(
        familyId: String,
        userId: String,
        now: Instant,
    ): Boolean
}
