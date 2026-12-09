package proov.domain.group.dto.response

import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.group.enums.GroupMemberRole

class GroupCreatedResponse private constructor(
    val groupId: String,

    val name: String,

    val capacity: Int,

    val inviteCode: String,

    val groupMemberId: String,

    val role: GroupMemberRole,
) {
    companion object {
        fun from(
            group: Group,
            member: GroupMember,
        ): GroupCreatedResponse {
            return GroupCreatedResponse(
                group.id,
                group.name,
                group.capacity,
                group.inviteCode,
                member.id,
                member.role,
            )
        }
    }
}
