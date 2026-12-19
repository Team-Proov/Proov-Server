package proov.domain.group.dto.response

import proov.domain.s3.dto.response.PhotoResponse
import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.group.entity.Group

@Schema(description = "수정한 뒤 실제로 저장된 모임 정보")
class GroupUpdatedResponse private constructor(
    val groupId: String,

    @field:Schema(description = "공백 등을 정리해 실제 저장한 모임 이름")
    val groupName: String,

    @field:Schema(description = "모임장을 포함한 최대 참여 인원")
    val maxMemberCount: Int,

    @field:Schema(description = "모임 대표 이미지. 기본 이미지면 null")
    val coverPhoto: PhotoResponse?,
) {
    companion object {
        fun from(
            group: Group,
            coverPhoto: PhotoResponse?,
        ): GroupUpdatedResponse {
            return GroupUpdatedResponse(
                groupId = group.id,
                groupName = group.name,
                maxMemberCount = group.capacity,
                coverPhoto = coverPhoto,
            )
        }
    }
}
