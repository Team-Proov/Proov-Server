package proov.domain.group.dto.response

import proov.domain.group.entity.Group

// 참여 중인 모임의 현재 초대 코드다. 초대할 때 조회하며 입장 전 코드 확인 응답과 구분한다.
class InviteCodeResponse private constructor(
    val groupId: String,
    val inviteCode: String,
) {
    companion object {
        fun from(
            group: Group,
        ): InviteCodeResponse {
            return InviteCodeResponse(group.id, group.inviteCode)
        }
    }
}
