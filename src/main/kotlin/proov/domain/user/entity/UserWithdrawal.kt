package proov.domain.user.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import proov.domain.user.enums.WithdrawalReason
import proov.global.common.entity.BaseCreatedEntity

// 탈퇴한 회원의 식별 정보는 지우더라도 서비스 개선에 쓸 탈퇴 이유는 따로 남긴다. 회원당 한 번만 기록한다.
@Entity
@Table(
    name = "user_withdrawals",
    comment = "회원 탈퇴 이유",
    uniqueConstraints = [
        UniqueConstraint(name = "uk_user_withdrawals_user_id", columnNames = ["user_id"]),
    ],
)
class UserWithdrawal protected constructor(
    @Column(nullable = false, length = 13, updatable = false, comment = "회원 IDX")
    val userId: String,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 40, updatable = false, comment = "탈퇴 이유")
    val reason: WithdrawalReason,

    @Column(length = WithdrawalReason.MAX_DETAIL_LENGTH, updatable = false, comment = "기타 탈퇴 이유의 상세 내용")
    val detail: String?,
) : BaseCreatedEntity() {
    @Id
    @Tsid
    @Column(length = 13, comment = "회원 탈퇴 이유 IDX")
    lateinit var id: String
        protected set

    companion object {
        fun create(
            userId: String,
            reason: WithdrawalReason,
            detail: String?,
        ): UserWithdrawal {
            // 요청 DTO를 거치지 않고 만들어도 이유별 상세 내용 규칙을 지킨다.
            val normalizedDetail = reason.normalizeDetail(detail)

            return UserWithdrawal(userId, reason, normalizedDetail)
        }
    }
}
