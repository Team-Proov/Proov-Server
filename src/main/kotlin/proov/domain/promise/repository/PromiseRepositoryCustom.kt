package proov.domain.promise.repository

import proov.domain.promise.dto.projection.GroupMemberRecordCountsProjection
import proov.domain.promise.dto.projection.PromiseDailyVerificationCountProjection
import proov.domain.promise.dto.projection.PromiseDeletionPreviewProjection
import proov.domain.promise.dto.projection.PromiseVerificationCountProjection
import java.time.Instant
import java.time.LocalDate

interface PromiseRepositoryCustom {
    // 진행 중인 모임에 현재 참여 중인 회원의 공약 가운데 조회 기간과 하루라도 겹치는 공약을 모임과 함께 읽는다. 달성률에 넣는 인증 수는 PromiseService가 날짜별로 따로 읽어 채운다.
    // 최근에 만들거나 참가한 모임의 공약부터, 같은 모임 안에서는 최근에 만든 공약부터 정렬한다.
    fun findUserPromisesWithVerificationCount(
        userId: String,
        periodStartsOn: LocalDate,
        periodEndsOn: LocalDate,
    ): List<PromiseVerificationCountProjection>

    // 여러 공약의 인증을 공약과 작성자 날짜별 개수로 읽는다. 달성률에 하루 목표와 주간 목표 상한을 적용하는 데 쓴다.
    fun findDailyVerificationCounts(
        promiseIds: List<String>,
    ): List<PromiseDailyVerificationCountProjection>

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

    // 진행 중인 모임에 만든 공약 가운데 기간이 오늘까지 남은 공약이 하나라도 있는지 확인한다. 아직 시작하지 않은 공약도 센다.
    fun existsInOngoingGroupByAuthorId(
        authorId: String,
        today: LocalDate,
    ): Boolean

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
