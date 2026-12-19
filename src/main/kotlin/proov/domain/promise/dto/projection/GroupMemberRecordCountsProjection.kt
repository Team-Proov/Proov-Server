package proov.domain.promise.dto.projection

import com.querydsl.core.annotations.QueryProjection

// 한 참여가 모임에 남긴 기록 수다. 나가기 전에 사라질 범위를 안내할 때 쓰며, 모임 나가기의 삭제 범위와 같다.
data class GroupMemberRecordCountsProjection @QueryProjection constructor(
    val promiseCount: Long,
    val verificationCount: Long,
    val receivedCheerCount: Long,
    val sentCheerCount: Long,
)
