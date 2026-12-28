package proov.domain.promise.repository

import proov.domain.promise.dto.projection.GroupMemberRecordCountsProjection
import proov.domain.promise.dto.projection.PromiseDeletionPreviewProjection
import java.time.Instant
import java.time.LocalDate

interface PromiseRepositoryCustom {
    // 회원이 해당 날짜에 하루 목표 횟수를 모두 채운 공약 수다. 종료된 모임과 나간 모임의 공약은 세지 않는다.
    fun countDailyTargetMetPromises(
        userId: String,
        date: LocalDate,
    ): Int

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

    fun findDeletionPreview(
        promiseId: String,
    ): PromiseDeletionPreviewProjection?

    fun countGroupMemberRecords(
        groupMemberId: String,
        groupId: String,
        userId: String,
    ): GroupMemberRecordCountsProjection
}
