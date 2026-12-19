package proov.domain.group.dto.response

import proov.domain.promise.dto.projection.GroupMemberRecordCountsProjection

class GroupLeavePreviewResponse private constructor(
    val groupName: String,
    val promiseCount: Long,
    val verificationCount: Long,
    val receivedCheerCount: Long,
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
