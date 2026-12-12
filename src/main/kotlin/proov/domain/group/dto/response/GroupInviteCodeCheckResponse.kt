package proov.domain.group.dto.response

import proov.domain.group.entity.Group

// 코드 확인은 모임 식별만 담당한다. 이름·정원·인원은 별도 초대 정보 조회에서 읽는다.
class GroupInviteCodeCheckResponse private constructor(
    val groupId: String,
) {
    companion object {
        fun from(
            group: Group,
        ): GroupInviteCodeCheckResponse {
            return GroupInviteCodeCheckResponse(group.id)
        }
    }
}
