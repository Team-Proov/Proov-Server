package proov.domain.group.dto.response

import proov.domain.group.entity.Group

class GroupPreviewResponse private constructor(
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
        ): GroupPreviewResponse {
            return GroupPreviewResponse(
                group.id,
                group.name,
                ownerNickname,
                group.capacity,
                memberCount,
                isJoined,
                memberCount >= group.capacity,
            )
        }
    }
}
