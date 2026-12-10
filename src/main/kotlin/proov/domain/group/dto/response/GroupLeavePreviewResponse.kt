package proov.domain.group.dto.response

data class GroupLeavePreviewResponse(
    val promiseCount: Long,
    val verificationCount: Long,
    val sentCheerCount: Long,
    val receivedCheerCount: Long,
)
