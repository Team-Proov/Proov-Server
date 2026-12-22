package proov.domain.promise.service

import proov.domain.promise.dto.projection.PromiseDeletionPreviewProjection
import proov.domain.promise.dto.projection.GroupMemberRecordCountsProjection
import proov.domain.promise.dto.projection.PromiseVerificationCountProjection
import proov.domain.group.entity.GroupMember
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.promise.dto.command.CreatePromiseCommand
import proov.domain.promise.dto.command.UpdatePromiseCommand
import proov.domain.promise.entity.Promise
import proov.domain.promise.policy.PromiseAchievementPolicy
import proov.domain.promise.repository.PromiseRepository
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock
import java.time.LocalDate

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

    // 홈 온보딩 단계에서 쓴다. 기간이 끝난 공약만 남은 회원은 다시 공약을 만들도록 안내하기 위해 오늘까지 기간이 남은 공약만 센다.
    fun hasPromiseInOngoingGroup(
        userId: String,
        today: LocalDate,
    ): Boolean {
        return promiseRepository.existsInOngoingGroupByAuthorId(userId, today)
    }

    // 회원이 진행 중인 모임에서 작성한 공약 가운데 조회 기간과 겹치는 공약을 누적 인증 수와 함께 읽는다.
    // 누적 인증 수는 달성률에 넣는 수라 하루 목표와 주간 목표까지만 센다. 홈 화면의 달성률에서 쓴다.
    fun getUserPromisesWithVerificationCount(
        userId: String,
        period: ClosedRange<LocalDate>,
    ): List<PromiseVerificationCountProjection> {
        val userPromises = promiseRepository.findUserPromisesWithVerificationCount(
            userId,
            period.start,
            period.endInclusive,
        )

        return withAchievedVerificationCounts(userPromises)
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

    // 참여가 이 모임에 남긴 기록 수를 한 번의 SELECT로 읽으므로 서비스 트랜잭션을 별도로 열지 않는다.
    fun countGroupMemberRecords(
        groupMember: GroupMember,
    ): GroupMemberRecordCountsProjection {
        return promiseRepository.countGroupMemberRecords(groupMember.id, groupMember.groupId, groupMember.userId)
    }

    // 같은 날 여러 번 인증해도 달성률에는 하루 목표와 주간 목표까지만 넣는다. 공약들의 날짜별 인증 수를 한 번에 읽어 상한을 적용한 수를 채운다.
    // 공약이 없으면 조회를 보내지 않는다.
    private fun withAchievedVerificationCounts(
        userPromises: List<PromiseVerificationCountProjection>,
    ): List<PromiseVerificationCountProjection> {
        if (userPromises.isEmpty()) {
            return userPromises
        }

        val promiseIds = userPromises.map { it.promise.id }
        val dailyCountsByPromise = promiseRepository.findDailyVerificationCounts(promiseIds).groupBy { it.promiseId }

        return userPromises.map { userPromise ->
            val promise = userPromise.promise
            val verificationCountsByDate = dailyCountsByPromise[promise.id].orEmpty()
                .associate { it.authorLocalDate to it.verificationCount }
            val achievedVerificationCount = PromiseAchievementPolicy.achievedVerificationCount(
                promise.startsOn,
                promise.endsOn,
                promise.weeklyTargetDays,
                promise.dailyTargetCount,
                verificationCountsByDate,
            )

            userPromise.copy(achievedVerificationCount = achievedVerificationCount)
        }
    }
}
