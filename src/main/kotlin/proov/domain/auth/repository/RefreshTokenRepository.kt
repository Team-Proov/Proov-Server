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
    @Query(
        """
            select token.userId
            from RefreshToken token
            where token.tokenHash = :tokenHash
        """,
    )
    fun findUserIdByTokenHash(
        tokenHash: String,
    ): String?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
        """
            select token
            from RefreshToken token
            where token.tokenHash = :tokenHash
        """,
    )
    fun findByTokenHashForUpdate(
        tokenHash: String,
    ): RefreshToken?

    // 회전 전후의 토큰을 모두 폐기해야 하므로 한 엔티티의 변경 감지가 아닌 JPQL 일괄 갱신을 사용한다.
    // 이 호출 뒤 같은 트랜잭션에서 기존 RefreshToken 객체를 다시 읽어 판단하지 않는다.
    @Modifying
    @Query(
        """
            update RefreshToken token
            set token.revokedAt = :revokedAt
            where token.sessionId = :sessionId
              and token.userId = :userId
              and token.revokedAt is null
        """,
    )
    fun revokeSession(
        sessionId: String,
        userId: String,
        revokedAt: Instant,
    )

    // 회원탈퇴는 모든 기기의 세션을 한 번에 끝낸다. 이미 폐기한 토큰의 폐기 시각은 바꾸지 않는다.
    @Modifying
    @Query(
        """
            update RefreshToken token
            set token.revokedAt = :revokedAt
            where token.userId = :userId
              and token.revokedAt is null
        """,
    )
    fun revokeAllByUserId(
        userId: String,
        revokedAt: Instant,
    )

    // 단순한 로그인 유효성 조건은 JPQL로 표현하고 회원 존재도 함께 확인한다.
    @Query(
        """
            select count(token) > 0
            from RefreshToken token, User member
            where member.id = token.userId
              and token.sessionId = :sessionId
              and token.userId = :userId
              and token.usedAt is null
              and token.revokedAt is null
              and token.expiresAt > :now
        """,
    )
    fun isSessionActive(
        sessionId: String,
        userId: String,
        now: Instant,
    ): Boolean

    // JPQL 일괄 삭제에는 정렬, 건수 제한과 SKIP LOCKED 행 잠금을 함께 지정할 수 없어 PostgreSQL 네이티브 쿼리를 사용한다.
    // 이미 잠긴 행을 건너뛰고 만료 시각이 이른 순서로 한 배치를 골라 같은 구문에서 삭제한다.
    @Modifying
    @Query(
        value = """
            delete from ${RefreshToken.TABLE_NAME}
            where id in (
                select id from ${RefreshToken.TABLE_NAME}
                where expires_at <= :now
                order by expires_at, id
                limit :batchSize
                for update skip locked
            )
        """,
        nativeQuery = true,
    )
    fun deleteExpiredBatch(
        now: Instant,
        batchSize: Int,
    )
}
