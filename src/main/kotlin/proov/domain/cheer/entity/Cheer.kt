package proov.domain.cheer.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Enumerated
import jakarta.persistence.EnumType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import org.hibernate.annotations.SQLDelete
import proov.domain.cheer.enums.CheerType
import proov.domain.verification.entity.Verification
import proov.global.common.entity.BaseEntity
import proov.global.common.time.TimeZones
import java.time.Instant
import java.time.LocalDate

@Entity
@Table(
    name = "cheers",
    comment = "응원",
    // 동시에 들어온 중복 전송은 DB 유니크 인덱스가 막는다. NULL은 서로 다른 값이라 각 인덱스는 자기 종류의 응원에만 걸린다.
    // 삭제된 응원은 중복으로 세지 않는다. 모임을 나가거나 내보내져 보낸 응원이 숨겨진 회원이 다시 입장하면 같은 인증과 공약에 다시 응원할 수 있다.
    // 표현식 인덱스로 선언해야 Hibernate가 WHERE를 지원하지 않는 UNIQUE 테이블 제약으로 바꾸지 않는다(GroupMember와 같은 방식).
    indexes = [
        Index(name = Cheer.VERIFICATION_UNIQUE_CONSTRAINT, columnList = "(sender_user_id), verification_id", unique = true, options = "WHERE deleted_at IS NULL"),
        Index(name = Cheer.DAILY_PROMISE_UNIQUE_CONSTRAINT, columnList = "(sender_user_id), promise_id, promise_cheer_date", unique = true, options = "WHERE deleted_at IS NULL"),
        Index(columnList = "sender_user_id, promise_id, verification_id, sent_at DESC, id DESC"),
        Index(columnList = "promise_id, type, sent_at DESC, id DESC"),
        Index(columnList = "verification_id, sent_at DESC, id DESC", options = "WHERE verification_id IS NOT NULL"),
    ],
)
@SQLDelete(sql = "UPDATE cheers SET deleted_at = statement_timestamp(), updated_at = statement_timestamp() WHERE id = ?")
class Cheer private constructor(
    @Column(nullable = false, length = 13, updatable = false, comment = "보낸 회원 IDX")
    val senderUserId: String,

    @Column(nullable = false, length = 13, updatable = false, comment = "공약 IDX")
    val promiseId: String,

    @Column(length = 13, updatable = false, comment = "인증 IDX")
    val verificationId: String?,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, updatable = false, comment = "응원 종류")
    val type: CheerType,

    // 하루 한 번 판정에 사용한 요청 시각이다. 잠금을 기다리다 자정을 넘어 저장돼도 같은 날짜로 기록한다.
    // JPA가 실제 저장 시 채우는 createdAt과 구분해 전송 상태와 받은 응원 정렬에 사용한다.
    @Column(nullable = false, updatable = false, comment = "응원 전송 일시")
    val sentAt: Instant,

    // 공약 응원의 하루 한 번 제약에 쓰는, 보낸 회원 시간대의 날짜다. 인증 응원은 비워 둔다.
    @Column(updatable = false, comment = "공약 응원 날짜")
    val promiseCheerDate: LocalDate?,
) : BaseEntity() {
    // 저장할 때 Hibernate가 ID를 채운다. 외부에서는 읽기만 허용하고 임의 변경은 막는다.
    @Id
    @Tsid
    @Column(length = 13, comment = "응원 IDX")
    lateinit var id: String
        protected set

    companion object {
        const val VERIFICATION_UNIQUE_CONSTRAINT = "uk_cheers_sender_verification"
        const val DAILY_PROMISE_UNIQUE_CONSTRAINT = "uk_cheers_sender_promise_date"

        // 전송 API는 잠금 전의 요청 시각을 넘긴다. 시각을 지정하지 않으면 객체 생성 시각을 기록한다.
        fun createForPromise(
            senderUserId: String,
            promiseId: String,
            type: CheerType,
            sentAt: Instant = Instant.now(),
            promiseCheerDate: LocalDate = sentAt.atZone(TimeZones.DEFAULT_USER_ZONE).toLocalDate(),
        ): Cheer {
            return Cheer(
                senderUserId = senderUserId,
                promiseId = promiseId,
                verificationId = null,
                type = type,
                sentAt = sentAt,
                promiseCheerDate = promiseCheerDate,
            )
        }

        fun createForVerification(
            senderUserId: String,
            verification: Verification,
            type: CheerType,
            sentAt: Instant = Instant.now(),
        ): Cheer {
            // 인증의 공약을 직접 가져와 서로 다른 공약과 인증이 연결되는 조합을 막는다.
            return Cheer(
                senderUserId = senderUserId,
                promiseId = verification.promiseId,
                verificationId = verification.id,
                type = type,
                sentAt = sentAt,
                promiseCheerDate = null,
            )
        }
    }
}
