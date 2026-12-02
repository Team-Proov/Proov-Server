package proov.domain.auth.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import proov.global.common.entity.BaseCreatedEntity
import java.time.Instant

@Entity
@Table(name = "refresh_tokens", indexes = [Index(name = "idx_refresh_family", columnList = "family_id"), Index(name = "idx_refresh_user", columnList = "user_id")])
class RefreshToken protected constructor(
    @Column(nullable = false, length = 13, columnDefinition = "varchar(13)", comment = "회원 IDX")
    val userId: String,
    @Column(nullable = false, length = 13, columnDefinition = "varchar(13)", comment = "로그인 세션 IDX")
    val familyId: String,
    // 저장소 유출만으로 재발급할 수 없도록 난수 토큰의 해시만 저장한다.
    @Column(nullable = false, length = 64, unique = true, comment = "토큰 해시")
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

    fun consume(
        consumedAt: Instant,
    ) {
        usedAt = consumedAt
    }

    companion object {
        fun create(
            userId: String,
            familyId: String,
            tokenHash: String,
            expiresAt: Instant,
        ): RefreshToken {
            return RefreshToken(userId, familyId, tokenHash, expiresAt)
        }
    }
}
