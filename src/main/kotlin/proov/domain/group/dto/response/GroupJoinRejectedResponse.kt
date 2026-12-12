package proov.domain.group.dto.response

import io.swagger.v3.oas.annotations.media.Schema

@Schema(description = "모임 입장 거절 시 화면을 갱신할 모임 정보")
class GroupJoinRejectedResponse(
    @field:Schema(description = "입장 판정 시점의 모임 카드 정보. 변경된 새 초대 코드는 포함하지 않음")
    val groupInfo: InviteCodeInfoResponse,
)
