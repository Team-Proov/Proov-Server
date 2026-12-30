package proov.domain.verification.facade

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.service.GroupService
import proov.domain.promise.service.PromiseService
import proov.domain.user.service.UserService
import proov.domain.verification.dto.command.CreateVerificationCommand
import proov.domain.verification.dto.command.GetMyVerificationsCommand
import proov.domain.verification.dto.command.GetPromiseVerificationsCommand
import proov.domain.verification.dto.response.MyVerificationListResponse
import proov.domain.verification.dto.response.PromiseVerificationListResponse
import proov.domain.verification.dto.response.VerificationCreatedResponse
import proov.domain.verification.dto.response.VerificationStreakResponse
import proov.domain.verification.dto.response.VerificationDetailResponse
import proov.domain.verification.service.VerificationService
import proov.global.common.time.TimeZones
import java.time.Clock
import java.time.temporal.ChronoUnit

@Component
class VerificationFacade(
    private val userService: UserService,
    private val promiseService: PromiseService,
    private val groupService: GroupService,
    private val verificationService: VerificationService,
    private val clock: Clock,
) {
    // 회원 확인부터 인증 저장과 온보딩 완료까지 한 트랜잭션으로 묶고, 모임과 공약 행 잠금도 이 경계가 끝날 때 해제한다.
    @Transactional
    fun createVerification(
        userId: String,
        command: CreateVerificationCommand,
    ): VerificationCreatedResponse {
        // 잠금을 기다리는 사이 자정이 지나도 요청에 진입한 시각의 날짜로 공약 기간을 판정한다.
        val recordedAtUtc = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val user = userService.getById(userId)
        val authorLocalDate = recordedAtUtc.atZone(user.timeZone ?: TimeZones.DEFAULT_USER_ZONE).toLocalDate()

        // 작성자 확인 후 모임 한 행을 잠근다. 종료와 참여 변경이 인증 저장과 겹치지 않게 하고 현재 참여를 다시 확인한다.
        val groupId = promiseService.getGroupIdForPromiseAuthor(userId, command.promiseId)
        val group = groupService.getOngoingGroupForUpdate(groupId)
        groupService.getGroupMemberId(userId, group.id)

        // 공약 수정과 삭제, 응원과 같은 모임 다음 공약 순서로 잠근다. 기간과 인증 방식은 잠근 뒤의 값으로 검증한다.
        val promise = promiseService.getPromiseForUpdate(command.promiseId)
        val verification = verificationService.createVerification(command, promise, recordedAtUtc, authorLocalDate)

        // 첫 인증이면 모임, 공약, 인증까지 온보딩을 모두 마친 회원으로 남긴다. 이미 마친 회원은 회원 행을 다시 쓰지 않는다.
        if (!user.onboardingCompleted) {
            userService.completeOnboarding(userId)
        }

        // 공약을 잠근 채 방금 저장한 인증까지 날짜별로 센다. 동시에 등록해도 등록 전후 달성률이 한 건씩 이어진다.
        val dailyVerificationCounts = verificationService.getDailyVerificationCounts(
            promise.id,
            promise.startsOn,
            promise.endsOn,
        )

        return VerificationCreatedResponse.of(verification, promise, dailyVerificationCounts)
    }

    // 공약 인증 내역 조회다. 회원과 조회 권한을 확인한 뒤 한 페이지를 읽는다. 읽기만 하므로 행을 잠그지 않는다.
    @Transactional(readOnly = true)
    fun getPromiseVerifications(
        userId: String,
        command: GetPromiseVerificationsCommand,
    ): PromiseVerificationListResponse {
        userService.getById(userId)

        // 같은 모임의 현재 참여자만 볼 수 있다. 없는 공약과 모임 밖 회원은 같은 404로 응답한다.
        val promiseAuthor = promiseService.getPromiseAuthor(userId, command.promiseId)
        val verificationPage = verificationService.getPromiseVerifications(command)

        // 응원과 함께 조회한 현재 페이지의 크기로는 전체 인증 수를 알 수 없어 공약 ID로 따로 센다.
        val verificationCount = verificationService.countPromiseVerifications(command.promiseId)

        return PromiseVerificationListResponse.from(promiseAuthor, userId, verificationCount, verificationPage)
    }

    // 나의 인증 기록 조회다. 공약 묶음의 머리 정보와 공약별 최신 인증을 한 번씩 읽어 조립한다.
    // 읽기 경계는 여기 하나이고 행을 잠그지 않는다.
    @Transactional(readOnly = true)
    fun getMyVerifications(
        userId: String,
        command: GetMyVerificationsCommand,
    ): MyVerificationListResponse {
        userService.getById(userId)

        // 공약 수가 늘어도 조회는 요약 한 번과 인증 한 번이다.
        val summaryPage = verificationService.getMyPromiseSummaries(userId, command)
        val promiseIds = summaryPage.items.map { it.promiseId }
        val verificationPages = verificationService.getLatestVerificationPages(promiseIds, command.recordSize)

        return MyVerificationListResponse.from(summaryPage, verificationPages)
    }

    @Transactional(readOnly = true)
    fun getVerificationStreak(
        userId: String,
    ): VerificationStreakResponse {
        // 조회하는 사이 자정이 지나도 요청에 진입한 시각의 회원 현지 날짜를 오늘로 본다.
        val requestedAt = clock.instant()
        val user = userService.getById(userId)

        // 오늘은 서버 시각과 회원이 지금 저장해 둔 시간대로 정한다. 시간대를 저장하지 않은 회원은 한국 시간을 쓴다.
        // 지난 인증의 날짜는 인증할 때 저장한 값을 쓰므로 여기서 구한 시간대로 다시 계산하지 않는다.
        val today = requestedAt.atZone(user.timeZone ?: TimeZones.DEFAULT_USER_ZONE).toLocalDate()

        val verificationStreak = verificationService.getVerificationStreak(userId, today)

        return VerificationStreakResponse.from(verificationStreak)
    }

    // 인증 한 건의 상세다. 같은 모임의 현재 참여자만 볼 수 있고, 없는 인증과 모임 밖 회원은 같은 404로 응답한다.
    @Transactional(readOnly = true)
    fun getVerificationDetail(
        userId: String,
        verificationId: String,
    ): VerificationDetailResponse {
        userService.getById(userId)
        val detail = verificationService.getVerificationDetail(userId, verificationId)

        return VerificationDetailResponse.from(detail, userId)
    }
}
