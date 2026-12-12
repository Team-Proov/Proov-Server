package proov.domain.group.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.group.entity.Group
import proov.domain.s3.dto.response.AttachedPhotoResponse

class GroupInvitationInfoResponse private constructor(
    val groupId: String,
    val name: String,
    val ownerNickname: String,
    val capacity: Int,
    val memberCount: Long,
    val isJoined: Boolean,
    val isFull: Boolean,

    @get:Schema(description = "모임 대표 사진과 5분간 유효한 조회 URL입니다. 기본 이미지를 사용하는 모임은 null입니다.")
    val coverPhoto: AttachedPhotoResponse?,
) {
    companion object {
        fun from(
            group: Group,
            ownerNickname: String,
            memberCount: Long,
            isJoined: Boolean,
            coverPhoto: AttachedPhotoResponse?,
        ): GroupInvitationInfoResponse {
            return GroupInvitationInfoResponse(
                groupId = group.id,
                name = group.name,
                ownerNickname = ownerNickname,
                capacity = group.capacity,
                memberCount = memberCount,
                isJoined = isJoined,
                isFull = memberCount >= group.capacity,
                coverPhoto = coverPhoto,
            )
        }
    }
}
