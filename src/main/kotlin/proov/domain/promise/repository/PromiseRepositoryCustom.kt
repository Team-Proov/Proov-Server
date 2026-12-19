package proov.domain.promise.repository

import java.time.Instant
import proov.domain.promise.dto.projection.GroupMemberRecordCountsProjection

interface PromiseRepositoryCustom {
    fun findGroupIdByPromiseIdAndViewerId(
        promiseId: String,
        viewerUserId: String,
    ): String?

    fun existsByIdAndViewerId(
        promiseId: String,
        viewerId: String,
    ): Boolean

    fun findGroupIdByPromiseIdAndAuthorId(
        promiseId: String,
        authorId: String,
    ): String?

    fun findGroupIdByPromiseId(
        promiseId: String,
    ): String?

    fun deleteVerificationsAndCheersByPromiseId(
        promiseId: String,
        deletedAt: Instant,
    )

    fun countGroupMemberRecords(
        groupMemberId: String,
        groupId: String,
        userId: String,
    ): GroupMemberRecordCountsProjection

    fun deleteGroupMemberRecords(
        groupMemberId: String,
        groupId: String,
        userId: String,
        deletedAt: Instant,
    )
}
