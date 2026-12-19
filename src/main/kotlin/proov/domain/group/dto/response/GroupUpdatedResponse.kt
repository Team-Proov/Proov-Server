package proov.domain.group.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.group.entity.Group

@Schema(description = "수정한 뒤 실제로 저장된 모임 정보")
class GroupUpdatedResponse private constructor(
    val groupId: String,

    @field:Schema(description = "공백 등을 정리해 실제 저장한 모임 이름")
    val groupName: String,

    @field:Schema(description = "모임장을 포함한 최대 참여 인원")
    val maxMemberCount: Int,
) {
    companion object {
        fun from(
            group: Group,
        ): GroupUpdatedResponse {
            return GroupUpdatedResponse(
                groupId = group.id,
                groupName = group.name,
                maxMemberCount = group.capacity,
            )
        }
    }
}
