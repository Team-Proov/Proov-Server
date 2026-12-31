package proov.domain.promise.service

import proov.domain.promise.dto.projection.PromiseAuthorProjection
import proov.domain.promise.dto.projection.PromiseDeletionPreviewProjection
import proov.domain.promise.dto.projection.GroupMemberRecordCountsProjection
import proov.domain.group.entity.GroupMember
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.promise.dto.command.CreatePromiseCommand
import proov.domain.promise.dto.command.UpdatePromiseCommand
import proov.domain.promise.dto.projection.PromiseSummaryProjection
import proov.domain.promise.dto.projection.PromiseWithGroupEndProjection
import proov.domain.promise.dto.projection.TodayPromiseProjection
import proov.domain.promise.entity.Promise
import proov.domain.promise.repository.PromiseRepository
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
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

    // 파사드가 모임 행을 잠그고 참여를 확인한 뒤 호출한다. 참여 삭제와 같은 트랜잭션에서 그 참여가 이 모임에 남긴 기록을 숨긴다.
    @Transactional
    fun deleteGroupMemberRecords(
        groupMember: GroupMember,
        deletedAt: Instant,
    ) {
        deleteGroupMemberRecords(listOf(groupMember), deletedAt)
    }

    // 탈퇴하는 회원의 모든 참여를 한 번에 처리한다. 모임 나가기와 내보내기도 동일한 네 번의 일괄 변경을 쓴다.
    @Transactional
    fun deleteGroupMemberRecords(
        memberships: List<GroupMember>,
        deletedAt: Instant,
    ) {
        val userId = memberships.firstOrNull()?.userId ?: return
        require(memberships.all { it.userId == userId }) { "같은 회원의 참여만 함께 정리할 수 있습니다." }

        promiseRepository.deleteGroupMemberRecords(
            groupMemberIds = memberships.map { it.id },
            groupIds = memberships.map { it.groupId },
            userId = userId,
            deletedAt = deletedAt,
        )
    }

    // 작성자 확인은 파사드가 먼저 끝낸다. 그 사이 삭제된 공약은 없는 공약으로 응답한다.
    fun getDeletionPreview(
        promiseId: String,
    ): PromiseDeletionPreviewProjection {
        return promiseRepository.findDeletionPreview(promiseId) ?: throw CustomException(ErrorCode.PROMISE_NOT_FOUND)
    }

    // 공약을 만든 적이 한 번이라도 있는지 확인한다. 기간이 끝난 공약, 삭제한 공약, 나간 모임과 종료된 모임의 공약도 포함한다.
    fun hasEverCreatedPromise(
        userId: String,
    ): Boolean {
        return promiseRepository.existsIncludingDeletedByAuthorId(userId)
    }

    // 회원이 해당 날짜에 하루 목표 횟수를 모두 채운 공약 수를 센다. 하루 세 번이 목표면 세 번을 인증해야 한 개다.
    fun countDailyTargetMetPromises(
        userId: String,
        date: LocalDate,
    ): Int {
        return promiseRepository.countDailyTargetMetPromises(userId, date)
    }

    // 회원이 진행 중인 모임에서 만든 공약 가운데 조회 기간과 하루라도 겹치는 공약이다. 홈의 기간별 평균 달성률에서 쓴다.
    fun getUserPromisesInPeriod(
        userId: String,
        startDate: LocalDate,
        endDate: LocalDate,
    ): List<Promise> {
        return promiseRepository.findUserPromisesInPeriod(userId, startDate, endDate)
    }

    fun getTodayPromises(
        userId: String,
        today: LocalDate,
    ): List<TodayPromiseProjection> {
        // 한 주는 월요일부터 일요일까지다.
        val mondayOfThisWeek = today.with(DayOfWeek.MONDAY)
        val sundayOfThisWeek = mondayOfThisWeek.plusDays(6)

        return promiseRepository.findTodayPromises(userId, today, mondayOfThisWeek, sundayOfThisWeek)
    }

    // 종료된 모임의 공약도 포함한다. 모임이 끝나기 전의 달성률이 남는 홈 캘린더에서 쓴다.
    fun getUserPromisesWithGroupEndInPeriod(
        userId: String,
        startDate: LocalDate,
        endDate: LocalDate,
    ): List<PromiseWithGroupEndProjection> {
        return promiseRepository.findUserPromisesWithGroupEndInPeriod(userId, startDate, endDate)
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

    // 같은 모임의 현재 참여자만 공약 작성자를 알 수 있다. 없는 공약과 모임 외부 접근은 같은 404로 응답한다.
    fun getPromiseAuthor(
        userId: String,
        promiseId: String,
    ): PromiseAuthorProjection {
        return promiseRepository.findAuthorByPromiseIdAndViewerId(promiseId, userId)
            ?: throw CustomException(ErrorCode.PROMISE_NOT_FOUND)
    }

    fun getPromiseGroupId(
        promiseId: String,
    ): String {
        return promiseRepository.findGroupIdByPromiseId(promiseId) ?: throw CustomException(ErrorCode.PROMISE_NOT_FOUND)
    }

    // 모임이 종료되어도 현재 참여자는 읽을 수 있다. 없는 공약과 모임 밖 회원은 같은 404로 응답한다.
    fun getPromiseSummary(
        viewerUserId: String,
        promiseId: String,
    ): PromiseSummaryProjection {
        return promiseRepository.findPromiseSummaryByIdAndViewerId(promiseId, viewerUserId)
            ?: throw CustomException(ErrorCode.PROMISE_NOT_FOUND)
    }

    // 참여 여부와 작성자를 공약과 함께 한 번에 읽는다. 없는 공약과 모임 밖 회원은 404, 같은 모임의 다른 참여자는 403이다.
    fun getPromiseForAuthor(
        userId: String,
        promiseId: String,
    ): Promise {
        val promiseDetail = promiseRepository.findPromiseDetailByIdAndViewerId(promiseId, userId)
            ?: throw CustomException(ErrorCode.PROMISE_NOT_FOUND)
        if (promiseDetail.authorUserId != userId) {
            throw CustomException(ErrorCode.FORBIDDEN)
        }

        return promiseDetail.promise
    }

    // 참여가 이 모임에 남긴 기록 수를 한 번의 SELECT로 읽으므로 서비스 트랜잭션을 별도로 열지 않는다.
    fun countGroupMemberRecords(
        groupMember: GroupMember,
    ): GroupMemberRecordCountsProjection {
        return promiseRepository.countGroupMemberRecords(groupMember.id, groupMember.groupId, groupMember.userId)
    }
}
