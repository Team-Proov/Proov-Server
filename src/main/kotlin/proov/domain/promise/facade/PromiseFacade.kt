package proov.domain.promise.facade

import proov.domain.promise.dto.response.PromiseDeletionPreviewResponse
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.service.GroupService
import proov.domain.promise.dto.command.CreatePromiseCommand
import proov.domain.promise.dto.command.UpdatePromiseCommand
import proov.domain.promise.dto.response.FriendGroupPromiseListResponse
import proov.domain.promise.dto.response.MyGroupPromiseListResponse
import proov.domain.promise.dto.response.PromiseDetailResponse
import proov.domain.promise.dto.response.PromiseSavedResponse
import proov.domain.promise.dto.response.PromiseSummaryResponse
import proov.domain.promise.dto.response.PromiseSummaryResponse.PromiseProgressResponse
import proov.domain.promise.service.PromiseService
import proov.domain.s3.service.S3Service
import proov.domain.user.service.UserService
import proov.domain.verification.service.VerificationService
import proov.global.common.time.TimeZones
import java.time.Clock
import java.time.DayOfWeek
import java.time.temporal.ChronoUnit

// 회원 확인, 모임 조회와 공약 저장을 연결하고 마지막에 응답을 만든다.
@Component
class PromiseFacade(
    private val userService: UserService,
    private val groupService: GroupService,
    private val promiseService: PromiseService,
    private val verificationService: VerificationService,
    private val s3Service: S3Service,
    private val clock: Clock,
) {
    @Transactional(readOnly = true)
    fun getFriendGroupPromises(
        userId: String,
        groupId: String,
    ): FriendGroupPromiseListResponse {
        val requestedAt = clock.instant()
        val user = userService.getById(userId)

        // 없는 모임과 현재 참여하지 않은 모임은 똑같이 거절한 뒤 공약을 읽는다.
        val group = groupService.getJoinedGroup(userId, groupId)

        // 응원을 저장할 때와 같은 회원 시간대의 오늘로 버튼 상태를 조회한다.
        val todayInUserTimeZone = user.toUserLocalDate(requestedAt)
        val promiseAchievements = groupService.getFriendPromiseAchievements(group, userId, todayInUserTimeZone)

        return FriendGroupPromiseListResponse.from(promiseAchievements)
    }

    @Transactional(readOnly = true)
    fun getMyGroupPromises(
        userId: String,
        groupId: String,
    ): MyGroupPromiseListResponse {
        userService.getById(userId)

        // 없는 모임과 현재 참여하지 않은 모임은 똑같이 거절한 뒤 공약을 읽는다.
        val group = groupService.getJoinedGroup(userId, groupId)
        val promiseAchievements = groupService.getMyPromiseAchievements(group, userId)

        return MyGroupPromiseListResponse.from(promiseAchievements)
    }

    @Transactional
    fun createPromise(
        userId: String,
        command: CreatePromiseCommand,
    ): PromiseSavedResponse {
        // DB 조회나 잠금을 기다리는 사이 자정이 지나도 이 요청의 날짜 기준은 바꾸지 않는다.
        val requestedAt = clock.instant()
        val user = userService.getById(userId)
        val today = requestedAt.atZone(user.timeZone ?: TimeZones.DEFAULT_USER_ZONE).toLocalDate()

        // 모임 한 행을 잠근 뒤 현재 참여를 확인해 종료나 참여 변경과 공약 저장이 겹치지 않게 한다.
        val group = groupService.getOngoingGroupForUpdate(command.groupId)
        val groupMemberId = groupService.getGroupMemberId(userId, group.id)

        // 하위 쓰기 서비스도 같은 트랜잭션에 참여하며, 저장된 실제 기간으로 완료 응답을 만든다.
        val promise = promiseService.createPromise(command, groupMemberId, today)

        return PromiseSavedResponse.from(promise, group)
    }

    @Transactional
    fun updatePromise(
        userId: String,
        command: UpdatePromiseCommand,
    ): PromiseSavedResponse {
        // 종료일의 과거 여부도 요청에 진입한 시각과 회원 시간대를 기준으로 한 번만 판단한다.
        val requestedAt = clock.instant()
        val user = userService.getById(userId)
        val today = requestedAt.atZone(user.timeZone ?: TimeZones.DEFAULT_USER_ZONE).toLocalDate()

        // 작성자 확인 후 모임 한 행을 잠근다. 모임 잠금은 아래 공약 수정이 끝날 때까지 유지한다.
        val groupId = promiseService.getGroupIdForPromiseAuthor(userId, command.promiseId)
        val group = groupService.getOngoingGroupForUpdate(groupId)
        groupService.getGroupMemberId(userId, group.id)

        // 모임 다음 공약 순서로 잠가 설정과 수정 횟수를 함께 변경한다.
        val promise = promiseService.updatePromise(command, today)

        return PromiseSavedResponse.from(promise, group)
    }

    // 삭제와 같은 사람만 볼 수 있다. 조회만 하므로 행을 잠그지 않고, 실제 삭제가 잠금 아래에서 다시 판정한다.
    @Transactional(readOnly = true)
    fun getDeletionPreview(
        userId: String,
        promiseId: String,
    ): PromiseDeletionPreviewResponse {
        userService.getById(userId)

        // 모임 밖 회원과 삭제한 모임은 404, 같은 모임의 다른 참여자는 403이다.
        promiseService.validatePromiseViewer(userId, promiseId)
        promiseService.getGroupIdForPromiseAuthor(userId, promiseId)

        // 팝업에 표시할 공약 제목과 함께 사라질 인증, 응원 수를 읽는다.
        return PromiseDeletionPreviewResponse.from(promiseService.getDeletionPreview(promiseId))
    }

    @Transactional
    fun deletePromise(
        userId: String,
        promiseId: String,
    ) {
        val requestedAt = clock.instant().truncatedTo(ChronoUnit.MICROS)
        userService.getById(userId)

        // 종료된 모임도 현재 참여 중인 작성자는 삭제할 수 있어 진행 여부는 검사하지 않는다.
        val groupId = promiseService.getGroupIdForPromiseAuthor(userId, promiseId)
        groupService.getGroupForUpdate(groupId)
        groupService.getGroupMemberId(userId, groupId)

        // 모임을 잠근 뒤 인증이 조회되는 동안 사진을 먼저 분리한다. 공약 삭제가 실패하면 분리도 롤백된다.
        // 실제 S3 객체는 커밋 후 사진 정리 작업에서 삭제한다.
        s3Service.detachPromiseVerificationImages(promiseId, requestedAt)
        promiseService.deletePromise(promiseId)
    }

    @Transactional(readOnly = true)
    fun getPromiseSummary(
        userId: String,
        promiseId: String,
    ): PromiseSummaryResponse {
        // 조회하는 사이 자정이 지나도 오늘이 바뀌지 않게 요청에 진입한 시각을 쓴다.
        val requestedAt = clock.instant()
        userService.getById(userId)

        // 없는 공약과 모임 밖 회원은 같은 404로 거절한다.
        val promiseSummary = promiseService.getPromiseSummary(userId, promiseId)
        val promise = promiseSummary.promise

        // 친구가 조회해도 작성자가 보는 연속 일수와 종료 여부가 나오도록 작성자의 오늘을 쓴다.
        val authorTimeZone = promiseSummary.authorTimeZone ?: TimeZones.DEFAULT_USER_ZONE
        val todayInAuthorTimeZone = requestedAt.atZone(authorTimeZone).toLocalDate()

        // 종료일 다음 날부터는 종료된 공약이다. 종료 카드에는 달성 현황이 없으므로 인증을 조회하지 않는다.
        if (promise.endsOn < todayInAuthorTimeZone) {
            return PromiseSummaryResponse.of(promiseSummary, progress = null, userId)
        }

        // 공약 전체 기간에 이 공약에 남긴 인증을 날짜별로 센다.
        val dailyVerificationCounts = verificationService.getDailyVerificationCounts(promise.id, promise.startsOn, promise.endsOn)
        val progress = PromiseProgressResponse.of(promiseSummary, dailyVerificationCounts, todayInAuthorTimeZone)

        return PromiseSummaryResponse.of(promiseSummary, progress, userId)
    }

    @Transactional(readOnly = true)
    fun getPromiseDetail(
        userId: String,
        promiseId: String,
    ): PromiseDetailResponse {
        // 조회하는 사이 자정이 지나도 이번 주가 바뀌지 않게 요청에 진입한 시각을 쓴다.
        val requestedAt = clock.instant()
        val user = userService.getById(userId)

        // 모임 밖 회원과 없는 공약은 404, 같은 모임의 다른 참여자는 403이다.
        val promise = promiseService.getPromiseForAuthor(userId, promiseId)

        // 이번 주는 작성자 시간대의 월요일부터 일요일까지다.
        val todayInUserTimeZone = user.toUserLocalDate(requestedAt)
        val mondayOfThisWeek = todayInUserTimeZone.with(DayOfWeek.MONDAY)
        val sundayOfThisWeek = todayInUserTimeZone.with(DayOfWeek.SUNDAY)

        // 이번 주에 이 공약에 남긴 인증을 날짜별로 센다.
        // 날짜가 더 이른 시간대로 옮기면 이미 인증한 날짜가 오늘보다 뒤일 수 있어 일요일까지 읽는다.
        val dailyVerificationCounts = verificationService.getDailyVerificationCounts(promise.id, mondayOfThisWeek, sundayOfThisWeek)

        return PromiseDetailResponse.of(promise, dailyVerificationCounts, todayInUserTimeZone)
    }
}
