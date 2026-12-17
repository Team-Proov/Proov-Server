package proov.domain.verification.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import jakarta.validation.constraints.Pattern
import org.hibernate.annotations.SQLDelete
import org.hibernate.validator.constraints.CodePointLength
import proov.global.common.entity.BaseEntity
import java.time.Instant
import java.time.LocalDate

@Entity
@Table(
    name = "verifications",
    comment = "공약 인증",
    indexes = [
        Index(columnList = "promise_id, verified_at DESC, id DESC"),
        Index(columnList = "promise_id, id DESC"),
        Index(columnList = "promise_id, verified_on"),
    ],
)
@SQLDelete(sql = "UPDATE verifications SET deleted_at = statement_timestamp(), updated_at = statement_timestamp() WHERE id = ?")
class Verification(
    @Column(nullable = false, length = 13, updatable = false, comment = "공약 IDX")
    val promiseId: String,

    // 사진만 선택한 공약의 인증은 본문이 없어 null이다. 사진은 이 행의 ID를 대상으로 따로 연결한다.
    // 본문이 있으면 Hibernate Validator의 기본 CodePointLength로 15~300 코드 포인트인지 검사한다.
    // 이모지처럼 UTF-16 두 칸을 쓰는 문자도 하나로 세어 PostgreSQL varchar의 길이와 맞춘다.
    // Pattern은 길이 검사와 별개로 공백만 작성한 본문을 거절한다. 두 검사 모두 null은 통과시킨다.
    @field:Pattern(regexp = "(?s).*\\P{javaWhitespace}.*")
    @field:CodePointLength(min = MIN_CONTENT_LENGTH, max = MAX_CONTENT_LENGTH)
    @Column(length = MAX_CONTENT_LENGTH, updatable = false, comment = "텍스트 인증 내용")
    val content: String?,

    // 서비스가 인증 가능 날짜를 판정할 때 사용한 Clock 시각을 그대로 저장한다.
    // JPA가 저장 중 채우는 createdAt과 다르며, 자정을 넘어 저장돼도 판정한 인증 날짜를 유지한다.
    @Column(name = "verified_at", nullable = false, updatable = false, comment = "인증 등록 일시")
    val recordedAt: Instant,

    // 인증한 순간 작성자의 시간대로 정한 달력 날짜다. 하루 인증 횟수와 달성률, 연속 인증 일수는 이 날짜로 센다.
    // 작성자가 나중에 다른 시간대로 옮겨도 이미 등록한 인증의 날짜는 바뀌지 않는다.
    @Column(name = "verified_on", nullable = false, updatable = false, comment = "인증한 현지 날짜")
    val verificationDate: LocalDate,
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
            content: String?,
            recordedAt: Instant,
            verificationDate: LocalDate,
        ): Verification {
            return Verification(
                promiseId = promiseId,
                content = content?.trim(),
                recordedAt = recordedAt,
                verificationDate = verificationDate,
            )
        }
    }
}
