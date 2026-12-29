package proov.domain.promise.repository

import proov.domain.promise.dto.projection.GroupMemberRecordCountsProjection
import proov.domain.promise.dto.projection.PromiseDeletionPreviewProjection
import proov.domain.promise.dto.projection.PromiseWithGroupEndProjection
import proov.domain.promise.entity.Promise
import java.time.Instant
import java.time.LocalDate

interface PromiseRepositoryCustom {
    // 회원이 해당 날짜에 하루 목표 횟수를 모두 채운 공약 수다. 종료된 모임과 나간 모임의 공약은 세지 않는다.
    fun countDailyTargetMetPromises(
        userId: String,
        date: LocalDate,
    ): Int

    // 진행 중인 모임에 현재 참여 중인 회원의 공약 가운데 조회 기간과 하루라도 겹치는 공약을 읽는다.
    fun findUserPromisesInPeriod(
        userId: String,
        startDate: LocalDate,
        endDate: LocalDate,
    ): List<Promise>

    // 종료된 모임의 공약도 모임의 종료 시각과 함께 읽는다. 나간 모임과 삭제된 모임의 공약은 읽지 않는다.
    fun findUserPromisesWithGroupEndInPeriod(
        userId: String,
        startDate: LocalDate,
        endDate: LocalDate,
    ): List<PromiseWithGroupEndProjection>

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
