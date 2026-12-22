package proov.domain.promise.service

import proov.domain.promise.dto.projection.PromiseDeletionPreviewProjection
import proov.domain.promise.dto.projection.GroupMemberRecordCountsProjection
import proov.domain.group.entity.GroupMember
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.promise.dto.PromiseDetailWithStatistics
import proov.domain.promise.dto.PromiseVerificationStatistics
import proov.domain.promise.dto.command.CreatePromiseCommand
import proov.domain.promise.dto.command.UpdatePromiseCommand
import proov.domain.promise.dto.projection.PromiseDetailProjection
import proov.domain.promise.entity.Promise
import proov.domain.promise.policy.PromiseAchievementPolicy
import proov.domain.promise.repository.PromiseRepository
import proov.domain.verification.policy.VerificationStreakPolicy
import proov.global.common.time.TimeZones
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

@Service
class PromiseService(
    private val promiseRepository: PromiseRepository,
    private val clock: Clock,
) {
    @Transactional
    fun createPromise(
        command: CreatePromiseCommand,
        groupMemberId: String,
        today: LocalDate,
    ): Promise {
        // 파사드가 확인한 참여에 공약을 생성하고, 입력 날짜의 검증과 첫 주 보정을 함께 적용한다.
        val promise = Promise.create(
            groupMemberId = groupMemberId,
            title = command.title,
            weeklyTargetDays = command.weeklyTargetDays,
            dailyTargetCount = command.dailyTargetCount,
            startsOn = command.startsOn,
            endsOn = command.endsOn,
            today = today,
            verificationMethods = command.verificationMethods,
        )

        return promiseRepository.save(promise)
    }

    @Transactional
    fun updatePromise(
        command: UpdatePromiseCommand,
        today: LocalDate,
    ): Promise {
        // 공약 한 행을 잠가 동시에 들어온 수정이 남은 횟수를 함께 소비하지 않게 한다.
        val promise = promiseRepository.findByIdForUpdate(command.promiseId)
            ?: throw CustomException(ErrorCode.PROMISE_NOT_FOUND)

        // 시작일 고정과 종료일 범위를 검증한 뒤 설정과 수정 횟수를 한 번에 변경한다.
        promise.revise(
            title = command.title,
            weeklyTargetDays = command.weeklyTargetDays,
            dailyTargetCount = command.dailyTargetCount,
            startsOn = command.startsOn,
            endsOn = command.endsOn,
            today = today,
            verificationMethods = command.verificationMethods,
        )

        return promise
    }

    @Transactional
    fun getPromise(
        promiseId: String,
    ): Promise {
        return promiseRepository.findById(promiseId).orElseThrow { CustomException(ErrorCode.PROMISE_NOT_FOUND) }
    }

    fun getPromiseForUpdate(
        promiseId: String,
    ): Promise {
        // 파사드가 먼저 모임 행을 잠근 뒤 호출한다. 수정과 삭제, 인증 저장에서 같은 공약 행을 보호한다.
        return promiseRepository.findByIdForUpdate(promiseId) ?: throw CustomException(ErrorCode.PROMISE_NOT_FOUND)
    }

    @Transactional
    fun deletePromise(
        promiseId: String,
    ) {
        // 동시 수정과 삭제를 같은 공약 행에서 순서대로 처리한다.
        val promise = promiseRepository.findByIdForUpdate(promiseId) ?: throw CustomException(ErrorCode.PROMISE_NOT_FOUND)

        // 경과 시간과 무관하게 연결된 인증과 응원을 모두 숨긴다. 공약 삭제와 함께 롤백된다.
        promiseRepository.deleteVerificationsAndCheersByPromiseId(promiseId, clock.instant())

        // JPA 삭제를 호출하면 엔티티의 @SQLDelete가 소프트 삭제와 버전 검증을 처리한다.
        promiseRepository.delete(promise)
    }

    // 작성자 확인은 파사드가 먼저 끝낸다. 그 사이 삭제된 공약은 없는 공약으로 응답한다.
    fun getDeletionPreview(
        promiseId: String,
    ): PromiseDeletionPreviewProjection {
        return promiseRepository.findDeletionPreview(promiseId) ?: throw CustomException(ErrorCode.PROMISE_NOT_FOUND)
    }

    fun getGroupIdForPromiseAuthor(
        userId: String,
        promiseId: String,
    ): String {
        val groupId = promiseRepository.findGroupIdByPromiseIdAndAuthorId(promiseId, userId)

        // 정상 요청은 모임 ID 한 값만 읽는다. 오류인 경우에만 없는 공약과 타인 공약을 구분한다.
        if (groupId != null) {
            return groupId
        }

        // 다른 회원의 공약이면 권한 오류로, 삭제되었거나 없는 공약이면 조회 오류로 구분한다.
        if (!promiseRepository.existsById(promiseId)) {
            throw CustomException(ErrorCode.PROMISE_NOT_FOUND)
        }

        throw CustomException(ErrorCode.FORBIDDEN)
    }

    fun getGroupIdForPromiseViewer(
        viewerUserId: String,
        promiseId: String,
    ): String {
        // 모임 밖 요청은 모임 행을 잠그기 전에 거절한다. 잠금 후의 현재 참여는 GroupService에서 다시 확인한다.
        return promiseRepository.findGroupIdByPromiseIdAndViewerId(promiseId, viewerUserId)
            ?: throw CustomException(ErrorCode.PROMISE_NOT_FOUND)
    }

    // 공약 작성자의 참여와 요청자의 현재 모임 참여를 한 조회로 확인한다. 모임이 종료되어도 읽기는 허용한다.
    fun validatePromiseViewer(
        userId: String,
        promiseId: String,
    ) {
        // 없는 공약과 모임 외부 접근은 같은 오류로 응답해 공약의 존재를 노출하지 않는다.
        if (!promiseRepository.existsByIdAndViewerId(promiseId, userId)) {
            throw CustomException(ErrorCode.PROMISE_NOT_FOUND)
        }
    }

    fun getPromiseGroupId(
        promiseId: String,
    ): String {
        return promiseRepository.findGroupIdByPromiseId(promiseId) ?: throw CustomException(ErrorCode.PROMISE_NOT_FOUND)
    }

    // 같은 모임 참여자인지 확인하고 최신 설정과 모임, 작성자 정보에 인증 통계를 더해 반환한다. 모임 밖 회원과 없는 공약은 같은 오류로 응답한다.
    fun getPromiseDetailWithStatistics(
        viewerUserId: String,
        promiseId: String,
    ): PromiseDetailWithStatistics {
        // 조회하는 사이 자정이 지나도 요청에 진입한 시각으로 연속 인증의 오늘을 한 번만 정한다.
        val requestedAt = clock.instant()

        return withStatistics(getPromiseDetail(viewerUserId, promiseId), requestedAt)
    }

    // 작성자 본인만 읽을 수 있는 상세다. 같은 모임의 다른 참여자는 권한 오류로, 모임 밖 회원과 없는 공약은 조회 오류로 응답한다.
    fun getAuthorPromiseDetailWithStatistics(
        userId: String,
        promiseId: String,
    ): PromiseDetailWithStatistics {
        val requestedAt = clock.instant()
        val detail = getPromiseDetail(userId, promiseId)
        if (detail.authorUserId != userId) {
            throw CustomException(ErrorCode.FORBIDDEN)
        }

        return withStatistics(detail, requestedAt)
    }

    private fun withStatistics(
        detail: PromiseDetailProjection,
        requestedAt: Instant,
    ): PromiseDetailWithStatistics {
        // 인증은 공약 작성자만 남기므로 "오늘"도 작성자의 시간대로 정한다. 같은 모임의 친구가 봐도 작성자가 보는 값과 같다.
        // 지난 인증의 날짜는 인증할 때 작성자 시간대로 저장해 둔 값을 읽어서, 같은 기준으로 날짜를 비교한다.
        val today = requestedAt.atZone(detail.authorTimeZone ?: TimeZones.DEFAULT_USER_ZONE).toLocalDate()
        val statistics = getVerificationStatistics(detail.promise, today)

        return PromiseDetailWithStatistics(detail, statistics)
    }

    private fun getPromiseDetail(
        viewerUserId: String,
        promiseId: String,
    ): PromiseDetailProjection {
        return promiseRepository.findPromiseDetailByIdAndViewerId(promiseId, viewerUserId)
            ?: throw CustomException(ErrorCode.PROMISE_NOT_FOUND)
    }

    // 누적 인증 수, 달성률에 넣는 인증 수, 오늘 인증 수, 현재 연속 인증 일수, 이번 주 달성 일수를 계산한다. 날짜는 인증할 때 저장한 값을 읽고, 오늘은 작성자 시간대로 정해 넘긴다.
    private fun getVerificationStatistics(
        promise: Promise,
        today: LocalDate,
    ): PromiseVerificationStatistics {
        val verificationCountsByDate = promiseRepository.findVerificationCountsByDate(promise.id)

        // 이번 주는 홈 달력과 같이 월요일부터다. 하루 목표 횟수를 모두 채운 날만 달성한 날로 센다.
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val thisWeekAchievedDays = verificationCountsByDate.count { (date, count) ->
            date in monday..today && count >= promise.dailyTargetCount
        }

        // 달성률에는 하루 목표와 주간 목표까지만 넣는다. 상한은 currentTargetVerificationCount()처럼 수정을 거친 현재 기간과 목표로 정해,
        // 수정 전 인증도 지금 설정의 상한으로 센다.
        val achievedVerificationCount = PromiseAchievementPolicy.achievedVerificationCount(
            promise.startsOn,
            promise.endsOn,
            promise.weeklyTargetDays,
            promise.dailyTargetCount,
            verificationCountsByDate,
        )

        // 같은 날 여러 번 인증해도 연속 일수는 하루로 세고, 누적 인증 수는 설정을 바꾸기 전 기록까지 모두 센다.
        return PromiseVerificationStatistics(
            verificationCountsByDate.values.sum(),
            achievedVerificationCount,
            verificationCountsByDate[today] ?: 0L,
            VerificationStreakPolicy.currentStreakDays(verificationCountsByDate.keys, today),
            thisWeekAchievedDays,
        )
    }

    // 참여가 이 모임에 남긴 기록 수를 한 번의 SELECT로 읽으므로 서비스 트랜잭션을 별도로 열지 않는다.
    fun countGroupMemberRecords(
        groupMember: GroupMember,
    ): GroupMemberRecordCountsProjection {
        return promiseRepository.countGroupMemberRecords(groupMember.id, groupMember.groupId, groupMember.userId)
    }
}
