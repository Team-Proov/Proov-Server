package proov.domain.verification.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.CheckConstraint
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import org.hibernate.annotations.SQLDelete
import org.hibernate.validator.constraints.CodePointLength
import proov.global.common.entity.BaseEntity
import proov.global.common.validation.TsidFormat
import java.time.Instant

@Entity
@Table(
    name = Verification.TABLE_NAME,
    comment = "공약 인증",
    indexes = [
        Index(name = "idx_verifications_pledge_verified_at", columnList = "pledge_id, verified_at DESC, id DESC"),
    ],
    check = [CheckConstraint(constraint = "char_length(content) between ${Verification.MIN_CONTENT_LENGTH} and ${Verification.MAX_CONTENT_LENGTH}")],
)
@SQLDelete(sql = "UPDATE ${Verification.TABLE_NAME} SET deleted_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP WHERE id = ?")
class Verification protected constructor(
    @field:Pattern(regexp = TsidFormat.PATTERN)
    @Column(name = "pledge_id", nullable = false, length = 13, columnDefinition = "varchar(13)", updatable = false, comment = "공약 IDX")
    val promiseId: String,

    @field:NotBlank
    @field:CodePointLength(
        min = MIN_CONTENT_LENGTH,
        max = MAX_CONTENT_LENGTH,
    )
    @Column(nullable = false, length = MAX_CONTENT_LENGTH, updatable = false, comment = "텍스트 인증 내용")
    val content: String,

    // 인증 등록 시각으로 인증 내역을 정렬하고 회원 현지 날짜의 실적을 계산한다.
    @Column(nullable = false, updatable = false, comment = "인증 등록 일시")
    val verifiedAt: Instant,
) : BaseEntity() {
    @Id
    @Tsid
    @Column(length = 13, columnDefinition = "varchar(13)", comment = "인증 IDX")
    lateinit var id: String
        protected set

    companion object {
        const val TABLE_NAME = "verifications"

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
