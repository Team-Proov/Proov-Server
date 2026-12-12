package proov.domain.group.dto.response

import proov.domain.group.entity.Group

class GroupInvitationInfoResponse private constructor(
    val groupId: String,
    val name: String,
    val ownerNickname: String,
    val capacity: Int,
    val memberCount: Long,
    val isJoined: Boolean,
    val isFull: Boolean,
) {
    companion object {
        fun from(
            group: Group,
            ownerNickname: String,
            memberCount: Long,
            isJoined: Boolean,
        ): GroupInvitationInfoResponse {
            return GroupInvitationInfoResponse(
                groupId = group.id,
                name = group.name,
                ownerNickname = ownerNickname,
                capacity = group.capacity,
                memberCount = memberCount,
                isJoined = isJoined,
                isFull = memberCount >= group.capacity,
            )
        }
    }
}
