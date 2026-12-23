package proov.domain.home.facade

import java.time.Clock
import java.time.DayOfWeek
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.service.GroupService
import proov.domain.home.dto.response.OnboardingResponse
import proov.domain.home.enums.OnboardingStep
import proov.domain.home.dto.response.HomeTodayVerificationResponse
import proov.domain.home.dto.response.HomeWeeklyAchievementResponse
import proov.domain.promise.service.PromiseService
import proov.domain.user.service.UserService
import proov.domain.verification.service.VerificationService

// 회원 확인과 홈 조회를 연결한다. 회원 시간대로 오늘을 정해 한 응답의 모든 집계가 같은 날짜 기준을 쓰게 한다.
@Component
class HomeFacade(
    private val userService: UserService,
    private val groupService: GroupService,
    private val promiseService: PromiseService,
    private val verificationService: VerificationService,
    private val clock: Clock,
) {
    // 오늘 날짜와 오늘 인증한 공약 수다. 공약을 읽지 않고 회원의 오늘 인증만 한 번에 읽는다.
    @Transactional(readOnly = true)
    fun getTodayVerification(
        userId: String,
    ): HomeTodayVerificationResponse {
        // 여러 조회를 거치는 사이 자정이 지나도 한 요청의 오늘은 진입한 시각으로 한 번만 정한다.
        val today = userService.getById(userId).todayAt(clock.instant())
        val verifiedPromiseCount = verificationService.countVerifiedPromisesOn(userId, today)

        return HomeTodayVerificationResponse.of(today, verifiedPromiseCount)
    }

    // 이번 주는 회원 시간대의 오늘이 속한 월요일부터 일요일까지로 고정한다.
    @Transactional(readOnly = true)
    fun getWeeklyAchievement(
        userId: String,
    ): HomeWeeklyAchievementResponse {
        // 여러 조회를 거치는 사이 자정이 지나도 한 요청의 오늘은 진입한 시각으로 한 번만 정한다.
        val today = userService.getById(userId).todayAt(clock.instant())
        val thisWeek = today.with(DayOfWeek.MONDAY)..today.with(DayOfWeek.SUNDAY)

        return HomeWeeklyAchievementResponse.from(thisWeek, promiseService.getUserPromisesWithVerificationCount(userId, thisWeek))
    }

    // 홈 온보딩 상태 조회 API에서 쓴다. 회원의 온보딩 완료 여부, 모임 참여 이력과 공약 상태로 이어서 안내할 단계를 정한다.
    @Transactional(readOnly = true)
    fun getOnboarding(
        userId: String,
    ): OnboardingResponse {
        val user = userService.getById(userId)
        // 기간이 끝난 공약에는 인증할 수 없으므로 회원 시간대의 오늘까지 기간이 남은 공약만 만든 공약으로 센다.
        val today = user.todayAt(clock.instant())

        // 첫 인증으로 온보딩을 마친 회원에게는 이후 모임을 나가거나 공약이 끝나도 다시 안내하지 않는다.
        // 모임 단계도 모임을 한 번이라도 만들거나 들어가면 마친 것으로 본다. 이후 모임을 나가거나 내보내지거나
        // 모임이 끝나 진행 중인 모임이 없어도 모임 단계로 되돌리지 않고 공약 만들기 단계부터 안내한다.
        val nextOnboardingStep = when {
            user.onboardingCompleted -> null
            !groupService.hasEverJoinedGroup(userId) -> OnboardingStep.JOIN_OR_CREATE_GROUP
            !promiseService.hasPromiseInOngoingGroup(userId, today) -> OnboardingStep.CREATE_FIRST_PROMISE
            else -> OnboardingStep.MAKE_FIRST_VERIFICATION
        }

        return OnboardingResponse.of(nextOnboardingStep)
    }
}
