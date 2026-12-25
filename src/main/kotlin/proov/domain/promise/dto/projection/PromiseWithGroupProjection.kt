package proov.domain.promise.dto.projection

import com.querydsl.core.annotations.QueryProjection
import proov.domain.promise.entity.Promise

// 공약과 그 공약을 만든 모임이다. 홈의 공약 카드에 모임 이름을 함께 보여 준다.
data class PromiseWithGroupProjection @QueryProjection constructor(
    val promise: Promise,
    val groupId: String,
    val groupName: String,
)
