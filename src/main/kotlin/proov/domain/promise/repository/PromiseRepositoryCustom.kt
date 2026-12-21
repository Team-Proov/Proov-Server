package proov.domain.promise.repository

import proov.domain.promise.dto.projection.PromiseAuthorProjection
import proov.domain.promise.dto.projection.GroupMemberRecordCountsProjection
import proov.domain.promise.dto.projection.PromiseDeletionPreviewProjection
import java.time.Instant

interface PromiseRepositoryCustom {
    fun findGroupIdByPromiseIdAndViewerId(
        promiseId: String,
        viewerUserId: String,
    ): String?

    fun findAuthorByPromiseIdAndViewerId(
        promiseId: String,
        viewerId: String,
    ): PromiseAuthorProjection?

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

    fun findDeletionPreview(
        promiseId: String,
    ): PromiseDeletionPreviewProjection?

    fun countGroupMemberRecords(
        groupMemberId: String,
        groupId: String,
        userId: String,
    ): GroupMemberRecordCountsProjection
}
