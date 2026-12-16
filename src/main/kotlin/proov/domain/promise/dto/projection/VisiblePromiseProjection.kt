package proov.domain.promise.dto.projection

import com.querydsl.core.annotations.QueryProjection
import proov.domain.promise.entity.Promise
import java.time.ZoneId

data class VisiblePromiseProjection @QueryProjection constructor(
    val promise: Promise,
    val groupId: String,
    val groupName: String,
    val ownerId: String,
    val ownerNickname: String,
    val ownerTimeZone: ZoneId?,
)
