package proov.domain.user.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import proov.domain.user.enums.WithdrawalReason
import proov.global.common.entity.BaseCreatedEntity

// 탈퇴 계정의 개인정보를 지우더라도 제품 개선용 탈퇴 사유는 별도로 보존한다.
@Entity
@Table(name = "user_withdrawals")
class UserWithdrawal protected constructor(
    @Column(nullable = false, length = 13, columnDefinition = "varchar(13)", unique = true, comment = "회원 IDX")
    val userId: String,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 40, comment = "탈퇴 사유")
    val reason: WithdrawalReason,

    @Column(length = 300, comment = "탈퇴 상세 사유")
    val detail: String?,
) : BaseCreatedEntity() {
    @Id
    @Tsid
    @Column(length = 13, columnDefinition = "varchar(13)", comment = "탈퇴 이력 IDX")
    lateinit var id: String
        protected set

    companion object {
        fun create(
            userId: String,
            reason: WithdrawalReason,
            detail: String?,
        ): UserWithdrawal {
            return UserWithdrawal(
                userId,
                reason,
                reason.normalizeDetail(detail),
            )
        }
    }
}
