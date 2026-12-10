package proov.domain.group.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import proov.domain.group.policy.GroupInviteCodePolicy
import proov.global.common.entity.BaseCreatedEntity

// 모임이 코드를 교체해도 발급 기록을 보존해서 과거 초대 링크가 다시 유효해지는 일을 막는다.
@Entity
@Table(
    name = "issued_group_invite_codes",
    comment = "모임 초대 코드 발급 이력",
)
class IssuedGroupInviteCode(
    code: String,
) : BaseCreatedEntity() {
    @Id
    @Column(length = GroupInviteCodePolicy.LENGTH, comment = "발급된 초대 코드")
    val code: String = GroupInviteCodePolicy.requireValid(code)
}
