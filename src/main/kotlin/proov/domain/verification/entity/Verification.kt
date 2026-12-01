package proov.domain.verification.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.CheckConstraint
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import org.hibernate.annotations.SQLDelete
import proov.global.common.entity.BaseEntity
import proov.global.common.validation.canonicalTsid
import java.time.Instant

@Entity
@Table(
    name = "verifications",
    comment = "공약 인증",
    indexes = [Index(columnList = "pledge_id, verified_at DESC, id DESC")],
    check = [CheckConstraint(constraint = "char_length(content) between 15 and 300")],
)
@SQLDelete(sql = "UPDATE verifications SET deleted_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP WHERE id = ?")
class Verification protected constructor(
    @Column(nullable = false, length = 13, columnDefinition = "varchar(13)", updatable = false, comment = "공약 IDX")
    val pledgeId: String,
    @Column(nullable = false, length = 300, updatable = false, comment = "텍스트 인증 내용")
    val content: String,
    // 버튼을 누른 시각과 DB에 기록된 시각은 다를 수 있어 완료 시각을 별도로 보존한다.
    @Column(nullable = false, updatable = false, comment = "인증 완료 일시")
    val verifiedAt: Instant,
) : BaseEntity() {
    @Id
    @Tsid
    @Column(length = 13, columnDefinition = "varchar(13)", comment = "인증 IDX")
    lateinit var id: String
        protected set

    companion object {
        fun create(
            pledgeId: String,
            content: String,
            verifiedAt: Instant,
        ): Verification {
            val normalizedContent = content.trim()
            require(normalizedContent.codePointCount(0, normalizedContent.length) in 15..300) {
                "인증 내용은 15자 이상 300자까지 입력할 수 있습니다."
            }
            return Verification(
                pledgeId = canonicalTsid(pledgeId),
                content = normalizedContent,
                verifiedAt = verifiedAt,
            )
        }
    }
}
