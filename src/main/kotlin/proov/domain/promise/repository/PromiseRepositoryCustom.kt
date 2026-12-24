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

    // 조회자가 공약이 있는 모임에 지금 참여 중이면 공약 작성자를, 공약이 없거나 볼 수 없으면 null을 반환한다.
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
