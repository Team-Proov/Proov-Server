package proov.domain.group.dto.response

import proov.domain.group.entity.GroupMember
import proov.domain.group.enums.GroupMemberRole
import java.time.Instant

class GroupJoinedResponse private constructor(
    val groupId: String,

    val groupMemberId: String,

    val role: GroupMemberRole,

    val createdAt: Instant,
) {
    companion object {
        fun from(member: GroupMember): GroupJoinedResponse {
            return GroupJoinedResponse(
                member.groupId,
                member.id,
                member.role,
                member.createdAt,
            )
        }
    }
}
