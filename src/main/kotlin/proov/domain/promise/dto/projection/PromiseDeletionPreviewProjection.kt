package proov.domain.promise.dto.projection

import com.querydsl.core.annotations.QueryProjection

// 공약을 삭제하면 함께 사라지는 범위다. 삭제 확인 팝업에 쓴다.
data class PromiseDeletionPreviewProjection @QueryProjection constructor(
    val promiseTitle: String,
    val verificationCount: Long,
    val receivedCheerCount: Long,
)
