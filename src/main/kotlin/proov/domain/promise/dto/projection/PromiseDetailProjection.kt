package proov.domain.promise.dto.projection

import com.querydsl.core.annotations.QueryProjection
import proov.domain.promise.entity.Promise
import java.time.ZoneId

data class PromiseDetailProjection @QueryProjection constructor(
    val promise: Promise,
    val groupId: String,
    val groupName: String,
    val authorUserId: String,
    val ownerNickname: String,
    val authorTimeZone: ZoneId?,
)
