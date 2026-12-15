package proov.domain.promise.dto

import proov.domain.group.entity.Group
import proov.domain.promise.entity.Promise
import proov.domain.user.entity.User
import java.time.ZoneId

// 조회한 회원이 볼 수 있는 공약과 그 모임, 작성자 정보다. 작성자의 시간대는 연속 인증 일수를 셀 때 오늘을 정하는 기준으로 쓴다.
class VisiblePromise private constructor(
    val promise: Promise,
    val groupId: String,
    val groupName: String,
    val ownerId: String,
    val ownerNickname: String,
    val ownerTimeZone: ZoneId?,
) {
    companion object {
        fun from(
            promise: Promise,
            group: Group,
            owner: User,
        ): VisiblePromise {
            return VisiblePromise(
                promise = promise,
                groupId = group.id,
                groupName = group.name,
                ownerId = owner.id,
                ownerNickname = owner.nickname,
                ownerTimeZone = owner.timeZone,
            )
        }
    }
}
