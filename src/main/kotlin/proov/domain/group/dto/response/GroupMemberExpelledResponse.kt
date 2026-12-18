package proov.domain.group.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.group.entity.Group

@Schema(description = "참여자를 내보낸 뒤 모임장이 다시 공유할 초대 코드")
class GroupMemberExpelledResponse private constructor(
    @field:Schema(description = "내보내기와 함께 새로 발급한 초대 코드. 이전 코드로는 더 이상 입장할 수 없음")
    val inviteCode: String,
) {
    companion object {
        fun from(
            group: Group,
        ): GroupMemberExpelledResponse {
            return GroupMemberExpelledResponse(group.inviteCode)
        }
    }
}
