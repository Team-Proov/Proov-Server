package proov.domain.group.dto.response

import proov.domain.group.entity.Group

class GroupCreatedResponse private constructor(
    val groupId: String,
    val inviteCode: String,
) {
    companion object {
        fun from(
            group: Group,
        ): GroupCreatedResponse {
            return GroupCreatedResponse(
                groupId = group.id,
                inviteCode = group.inviteCode,
            )
        }
    }
}
