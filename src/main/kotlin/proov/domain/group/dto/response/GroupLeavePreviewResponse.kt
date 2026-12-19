package proov.domain.group.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.promise.dto.projection.GroupMemberRecordCountsProjection

@Schema(description = "모임 나가기 확인 팝업에 표시할 정보")
class GroupLeavePreviewResponse private constructor(
    val groupName: String,

    @field:Schema(description = "이 모임에 만든 내 공약 수")
    val promiseCount: Long,

    @field:Schema(description = "내 공약에 등록한 인증 수")
    val verificationCount: Long,

    @field:Schema(description = "내 공약과 그 인증에 친구들이 보낸 응원 수")
    val receivedCheerCount: Long,

    @field:Schema(description = "내가 이 모임 친구들의 공약과 인증에 보낸 응원 수")
    val sentCheerCount: Long,
) {
    companion object {
        fun from(
            groupName: String,
            recordCount: GroupMemberRecordCountsProjection,
        ): GroupLeavePreviewResponse {
            return GroupLeavePreviewResponse(
                groupName = groupName,
                promiseCount = recordCount.promiseCount,
                verificationCount = recordCount.verificationCount,
                receivedCheerCount = recordCount.receivedCheerCount,
                sentCheerCount = recordCount.sentCheerCount,
            )
        }
    }
}
