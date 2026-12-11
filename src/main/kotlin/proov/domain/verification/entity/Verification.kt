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
    @Column(nullable = false, length = 13, updatable = false, comment = "공약 IDX")
    val promiseId: String,

    // Hibernate Validator의 기본 CodePointLength로 인증 본문이 15~300 코드 포인트인지 검사한다.
    // 이모지처럼 UTF-16 두 칸을 쓰는 문자도 하나로 세어 PostgreSQL varchar의 길이와 맞춘다.
    // NotBlank는 길이 검사와 별개로 공백만 작성한 본문을 거절한다.
    @field:NotBlank
    @field:CodePointLength(min = MIN_CONTENT_LENGTH, max = MAX_CONTENT_LENGTH)
    @Column(nullable = false, length = MAX_CONTENT_LENGTH, updatable = false, comment = "텍스트 인증 내용")
    val content: String,

    // 서비스가 인증 가능 날짜를 판정할 때 사용한 Clock 시각을 그대로 저장한다.
    // JPA가 저장 중 채우는 createdAt과 다르며, 자정을 넘어 저장돼도 판정한 인증 날짜를 유지한다.
    @Column(nullable = false, updatable = false, comment = "인증 등록 일시")
    val verifiedAt: Instant,
) : BaseEntity() {
    // 저장할 때 Hibernate가 ID를 채운다. 외부에서는 읽기만 허용하고 임의 변경은 막는다.
    @Id
    @Tsid
    @Column(length = 13, comment = "인증 IDX")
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
