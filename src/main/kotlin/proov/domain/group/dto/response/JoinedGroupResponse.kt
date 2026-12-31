package proov.domain.group.dto.response

import io.swagger.v3.oas.annotations.media.Schema

@Schema(description = "입장에 성공했거나 이미 참여 중인 모임")
class JoinedGroupResponse(
    @field:Schema(
        description = "입장한 모임 ID. 해당 모임 화면으로 이동할 때 사용",
        example = "0KZ8Q3V7R2M4T",
    )
    val groupId: String,
)
