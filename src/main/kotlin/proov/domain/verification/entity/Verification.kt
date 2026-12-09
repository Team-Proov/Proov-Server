package proov.domain.verification.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import jakarta.validation.constraints.NotBlank
import org.hibernate.annotations.SQLDelete
import org.hibernate.validator.constraints.CodePointLength
import proov.global.common.entity.BaseEntity
import java.time.Instant

@Entity
@Table(
    name = "verifications",
    comment = "공약 인증",
    indexes = [
        Index(columnList = "promise_id, verified_at DESC, id DESC"),
    ],
)
@SQLDelete(sql = "UPDATE verifications SET deleted_at = statement_timestamp(), updated_at = statement_timestamp() WHERE id = ?")
class Verification(
    @Column(
        nullable = false,
        length = 13,
        updatable = false,
        comment = "공약 IDX",
    )
    val promiseId: String,

    @field:NotBlank
    @field:CodePointLength(
        min = MIN_CONTENT_LENGTH,
        max = MAX_CONTENT_LENGTH,
    )
    @Column(
        nullable = false,
        length = MAX_CONTENT_LENGTH,
        updatable = false,
        comment = "텍스트 인증 내용",
    )
    val content: String,

    // 인증 등록 시각으로 인증 내역을 정렬하고 회원 현지 날짜의 실적을 계산한다.
    @Column(
        nullable = false,
        updatable = false,
        comment = "인증 등록 일시",
    )
    val verifiedAt: Instant,
) : BaseEntity() {
    @Id
    @Tsid
    @Column(
        length = 13,
        comment = "인증 IDX",
    )
    lateinit var id: String
        protected set

    companion object {
        const val MIN_CONTENT_LENGTH = 15
        const val MAX_CONTENT_LENGTH = 300

        fun create(
            promiseId: String,
            content: String,
            verifiedAt: Instant,
        ): Verification {
            return Verification(
                promiseId = promiseId,
                content = content.trim(),
                verifiedAt = verifiedAt,
            )
        }
    }
}
