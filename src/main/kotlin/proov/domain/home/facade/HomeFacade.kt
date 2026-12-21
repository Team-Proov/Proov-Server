package proov.domain.home.facade

import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.service.GroupService
import proov.domain.home.dto.response.OnboardingResponse
import proov.domain.home.enums.OnboardingStep
import proov.domain.home.dto.response.HomeTodayVerificationResponse
import proov.domain.home.dto.response.HomeWeeklyAchievementResponse
import proov.domain.home.service.HomeService
import proov.domain.promise.service.PromiseService
import proov.domain.user.service.UserService
import proov.global.common.time.TimeZones

// 회원 확인과 홈 조회를 연결한다. 회원 시간대로 오늘을 정해 한 응답의 모든 집계가 같은 날짜 기준을 쓰게 한다.
@Component
class HomeFacade(
    private val userService: UserService,
    private val homeService: HomeService,
    private val groupService: GroupService,
    private val promiseService: PromiseService,
    private val clock: Clock,
) {
    // 오늘 날짜와 오늘 인증한 공약 수다. 공약을 읽지 않고 회원의 오늘 인증만 한 번에 읽는다.
    @Transactional(readOnly = true)
    fun getTodayVerification(
        userId: String,
    ): HomeTodayVerificationResponse {
        val today = getToday(userId)
        val todayVerifications = homeService.getUserVerifications(userId, today..today)

        return HomeTodayVerificationResponse.from(today, todayVerifications)
    }

    // 이번 주는 회원 시간대의 오늘이 속한 월요일부터 일요일까지로 고정한다.
    @Transactional(readOnly = true)
    fun getWeeklyAchievement(
        userId: String,
    ): HomeWeeklyAchievementResponse {
        val today = getToday(userId)
        val thisWeek = today.with(DayOfWeek.MONDAY)..today.with(DayOfWeek.SUNDAY)

        return HomeWeeklyAchievementResponse.from(thisWeek, homeService.getPromises(userId, thisWeek))
    }

    // 홈 온보딩 상태 조회 API에서 쓴다. 회원의 온보딩 완료 여부와 모임, 공약 상태로 이어서 안내할 단계를 정한다.
    @Transactional(readOnly = true)
    fun getOnboarding(
        userId: String,
    ): OnboardingResponse {
        val user = userService.getById(userId)

        // 첫 인증으로 온보딩을 마친 회원에게는 이후 모임을 나가거나 공약이 끝나도 다시 안내하지 않는다.
        val nextOnboardingStep = when {
            user.onboardingCompleted -> null
            !groupService.hasOngoingGroup(userId) -> OnboardingStep.JOIN_OR_CREATE_GROUP
            !promiseService.hasPromiseInOngoingGroup(userId) -> OnboardingStep.CREATE_FIRST_PROMISE
            else -> OnboardingStep.MAKE_FIRST_VERIFICATION
        }

        return OnboardingResponse.of(nextOnboardingStep)
    }

    // 여러 조회를 거치는 사이 자정이 지나도 한 요청의 오늘은 진입한 시각으로 한 번만 정한다.
    private fun getToday(
        userId: String,
    ): LocalDate {
        val requestedAt = clock.instant()
        val timeZone = userService.getById(userId).timeZone ?: TimeZones.DEFAULT_USER_ZONE

        return requestedAt.atZone(timeZone).toLocalDate()
    }
}
