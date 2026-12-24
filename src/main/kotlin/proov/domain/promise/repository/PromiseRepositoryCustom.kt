package proov.domain.promise.repository

import proov.domain.promise.dto.projection.GroupMemberRecordCountsProjection
import proov.domain.promise.dto.projection.PromiseDeletionPreviewProjection
import proov.domain.promise.entity.Promise
import java.time.Instant
import java.time.LocalDate

interface PromiseRepositoryCustom {
    // 진행 중인 모임에 현재 참여 중인 회원의 공약 가운데 조회 기간과 하루라도 겹치는 공약을 읽는다.
    fun findUserPromisesInPeriod(
        userId: String,
        periodStartsOn: LocalDate,
        periodEndsOn: LocalDate,
    ): List<Promise>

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
