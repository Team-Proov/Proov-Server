package proov.domain.group.dto.response

import proov.domain.s3.dto.response.PhotoResponse
import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.group.dto.projection.InviteCodeInfoProjection
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

@Schema(description = "초대 코드로 확인한 모임의 미리보기와 입장 가능 상태")
class InviteCodeInfoResponse private constructor(
    @field:Schema(description = "코드로 확인한 모임 ID. 실제 입장 요청의 경로에 사용", example = "0KZ8Q3V7R2M4T")
    val groupId: String,

    @field:Schema(description = "현재 모임 이름", example = "매일 한 걸음")
    val groupName: String,

    @field:Schema(description = "모임 카드에 표시할 모임장 닉네임", example = "성실한 수달")
    val ownerNickname: String,

    @field:Schema(description = "모임장을 포함한 최대 참여 인원", example = "10")
    val maxMemberCount: Int,

    @field:Schema(description = "조회 또는 입장 판정 시점의 참여 인원. 모임장 포함", example = "9")
    val currentMemberCount: Long,

    @field:Schema(description = "요청한 회원이 이미 해당 모임에 참여 중인지 여부", example = "false")
    val isAlreadyJoined: Boolean,

    @field:Schema(description = "현재 참여 인원이 최대 참여 인원 이상인지 여부. 이미 참여 중인 회원의 기존 모임 이동은 막지 않음", example = "false")
    val isFull: Boolean,

    @field:Schema(description = "모임 대표 이미지. 기본 이미지면 null")
    val coverPhoto: PhotoResponse?,
) {
    companion object {
        fun from(
            inviteCodeInfo: InviteCodeInfoProjection,
            coverPhoto: PhotoResponse?,
        ): InviteCodeInfoResponse {
            val group = inviteCodeInfo.targetGroup
            // 모임장 정보가 없으면 화면에 필요한 데이터가 불완전하므로 조회 불가로 응답한다.
            val ownerNickname = inviteCodeInfo.ownerNickname ?: throw CustomException(ErrorCode.GROUP_NOT_FOUND)

            return InviteCodeInfoResponse(
                groupId = group.id,
                groupName = group.name,
                ownerNickname = ownerNickname,
                maxMemberCount = group.capacity,
                currentMemberCount = inviteCodeInfo.memberCount,
                isAlreadyJoined = inviteCodeInfo.joined,
                isFull = inviteCodeInfo.memberCount >= group.capacity,
                coverPhoto = coverPhoto,
            )
        }
    }
}
