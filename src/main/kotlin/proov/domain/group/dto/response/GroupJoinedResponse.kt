package proov.domain.group.dto.response

import proov.domain.group.entity.GroupMember
import proov.domain.group.enums.GroupMemberRole

class GroupJoinedResponse private constructor(
    val groupId: String,
    val groupMemberId: String,
    val role: GroupMemberRole,
) {
    companion object {
        fun from(
            member: GroupMember,
        ): GroupJoinedResponse {
            return GroupJoinedResponse(
                groupId = member.groupId,
                groupMemberId = member.id,
                role = member.role,
            )
        }
    }
}
