package proov.domain.auth.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import proov.global.common.entity.BaseCreatedEntity
import java.time.Instant

@Entity
@Table(
    name = RefreshToken.TABLE_NAME,
    uniqueConstraints = [
        UniqueConstraint(name = "uk_refresh_tokens_token_hash", columnNames = ["token_hash"]),
    ],
    indexes = [
        Index(name = "idx_refresh_tokens_session_id", columnList = "session_id"),
        Index(name = "idx_refresh_tokens_user_id", columnList = "user_id"),
        Index(name = "idx_refresh_tokens_expires_at", columnList = "expires_at"),
        Index(name = "idx_refresh_tokens_active_session", columnList = "session_id, user_id, expires_at", options = "WHERE used_at IS NULL AND revoked_at IS NULL"),
    ],
)
class RefreshToken protected constructor(
    @Column(nullable = false, length = 13, columnDefinition = "varchar(13)", comment = "회원 IDX")
    val userId: String,

    // 한 번 로그인해서 받은 토큰들은 재발급을 거쳐도 같은 세션 ID를 사용한다.
    @Column(nullable = false, length = 13, columnDefinition = "varchar(13)", comment = "로그인 세션 IDX")
    val sessionId: String,

    // 저장소 유출만으로 재발급할 수 없도록 난수 토큰의 해시만 저장한다.
    @Column(nullable = false, length = 64, comment = "토큰 해시")
    val tokenHash: String,

    @Column(nullable = false, comment = "토큰 만료 일시")
    val expiresAt: Instant,
) : BaseCreatedEntity() {
    @Id
    @Tsid
    @Column(length = 13, columnDefinition = "varchar(13)", comment = "재발급 토큰 IDX")
    lateinit var id: String
        protected set

    @Column(comment = "토큰 사용 일시")
    var usedAt: Instant? = null
        protected set

    @Column(comment = "토큰 폐기 일시")
    var revokedAt: Instant? = null
        protected set

    companion object {
        const val TABLE_NAME = "refresh_tokens"

        fun create(
            userId: String,
            sessionId: String,
            tokenHash: String,
            expiresAt: Instant,
        ): RefreshToken {
            return RefreshToken(userId, sessionId, tokenHash, expiresAt)
        }
    }

    fun consume(
        consumedAt: Instant,
    ) {
        usedAt = consumedAt
    }
}
