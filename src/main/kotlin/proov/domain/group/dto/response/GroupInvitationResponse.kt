package proov.domain.group.dto.response

import proov.domain.group.entity.Group

class GroupInvitationResponse private constructor(
    val groupId: String,

    val inviteCode: String,
) {
    companion object {
        fun from(group: Group): GroupInvitationResponse {
            return GroupInvitationResponse(
                group.id,
                group.inviteCode,
            )
        }
    }
}
