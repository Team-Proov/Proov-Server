package proov.domain.group.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.group.repository.InviteCodeInfo
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

@Schema(description = "초대 코드로 확인한 모임의 미리보기와 입장 가능 상태")
class InviteCodeInfoResponse private constructor(
    @field:Schema(description = "코드로 확인한 모임 ID. 실제 입장 요청의 경로에 사용", example = "0KZ8Q3V7R2M4T")
    val groupId: String,

    @field:Schema(description = "현재 모임 이름", example = "매일 한 걸음")
    val groupName: String,

    @field:Schema(description = "모임장 닉네임. 모임장이 탈퇴해 종료된 모임은 null", example = "성실한 수달")
    val ownerNickname: String?,

    @field:Schema(description = "모임장을 포함한 최대 참여 인원", example = "10")
    val maxMemberCount: Int,

    @field:Schema(description = "조회 또는 입장 판정 시점의 참여 인원. 모임장 포함", example = "9")
    val currentMemberCount: Long,

    @field:Schema(description = "요청한 회원이 이미 해당 모임에 참여 중인지 여부", example = "false")
    val isAlreadyJoined: Boolean,

    @field:Schema(description = "현재 참여 인원이 최대 참여 인원 이상인지 여부. 이미 참여 중인 회원의 기존 모임 이동은 막지 않음", example = "false")
    val isFull: Boolean,
) {
    companion object {
        fun from(
            inviteCodeInfo: InviteCodeInfo,
        ): InviteCodeInfoResponse {
            val group = inviteCodeInfo.targetGroup
            // 미리보기 후 모임장이 탈퇴해도 입장 거절 카드와 GROUP_ENDED를 함께 보낸다. 진행 중인 모임에는 모임장이 필요하다.
            val ownerNickname = inviteCodeInfo.ownerNickname
            if (ownerNickname == null && group.endedAt == null) {
                throw CustomException(ErrorCode.GROUP_NOT_FOUND)
            }

            return InviteCodeInfoResponse(
                groupId = group.id,
                groupName = group.name,
                ownerNickname = ownerNickname,
                maxMemberCount = group.capacity,
                currentMemberCount = inviteCodeInfo.memberCount,
                isAlreadyJoined = inviteCodeInfo.joined,
                isFull = inviteCodeInfo.memberCount >= group.capacity,
            )
        }
    }
}
