package proov.domain.promise.dto.projection

import com.querydsl.core.annotations.QueryProjection
import proov.domain.promise.entity.Promise

data class PromiseDetailProjection @QueryProjection constructor(
    val promise: Promise,
    val authorUserId: String,
)
