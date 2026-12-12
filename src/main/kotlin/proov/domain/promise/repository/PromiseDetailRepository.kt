package proov.domain.promise.repository

import proov.domain.group.entity.Group
import proov.domain.promise.entity.Promise
import proov.domain.user.entity.User
import java.time.LocalDate

interface PromiseDetailRepository {
    fun findVisibleDetail(
        promiseId: String,
        viewerId: String,
    ): VisiblePromise?

    fun summarizeActivity(
        promiseId: String,
        today: LocalDate,
    ): PromiseActivity
}

data class PromiseActivity(
    val verificationCount: Long,
    val currentStreakDays: Int,
)

class VisiblePromise private constructor(
    val promise: Promise,
    val groupId: String,
    val groupName: String,
    val ownerId: String,
    val ownerNickname: String,
) {
    companion object {
        fun from(
            promise: Promise,
            group: Group,
            owner: User,
        ): VisiblePromise {
            return VisiblePromise(promise, group.id, group.name, owner.id, owner.nickname)
        }
    }
}
