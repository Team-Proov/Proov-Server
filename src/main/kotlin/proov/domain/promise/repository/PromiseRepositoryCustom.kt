package proov.domain.promise.repository

import proov.domain.promise.dto.projection.PromiseAuthorProjection
import proov.domain.promise.dto.projection.GroupMemberRecordCountsProjection
import proov.domain.promise.dto.projection.PromiseDeletionPreviewProjection
import proov.domain.promise.dto.projection.PromiseDetailProjection
import proov.domain.promise.dto.projection.PromiseSummaryProjection
import proov.domain.promise.dto.projection.PromiseWithGroupEndProjection
import proov.domain.promise.dto.projection.TodayPromiseProjection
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

    // 진행 중인 모임에 참여 중인 회원의 오늘 공약을 최근에 만든 순서로 읽는다.
    // 오늘 하루 목표를 채웠거나 이번 주에 하루 목표를 채운 날이 주간 목표 일수에 도달하면 완료다.
    fun findTodayPromises(
        userId: String,
        today: LocalDate,
        mondayOfThisWeek: LocalDate,
        sundayOfThisWeek: LocalDate,
    ): List<TodayPromiseProjection>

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

    fun deleteGroupMemberRecords(
        groupMemberIds: List<String>,
        groupIds: List<String>,
        userId: String,
        deletedAt: Instant,
    )

    // 조회자가 지금 참여 중인 모임의 공약이면 공약과 모임, 작성자를, 공약이 없거나 볼 수 없으면 null을 반환한다.
    fun findPromiseSummaryByIdAndViewerId(
        promiseId: String,
        viewerUserId: String,
    ): PromiseSummaryProjection?

    // 조회자가 공약이 있는 모임에 지금 참여 중이면 공약과 작성자를, 공약이 없거나 볼 수 없으면 null을 반환한다.
    fun findPromiseDetailByIdAndViewerId(
        promiseId: String,
        viewerUserId: String,
    ): PromiseDetailProjection?

    fun findDeletionPreview(
        promiseId: String,
    ): PromiseDeletionPreviewProjection?

    fun countGroupMemberRecords(
        groupMemberId: String,
        groupId: String,
        userId: String,
    ): GroupMemberRecordCountsProjection
}
