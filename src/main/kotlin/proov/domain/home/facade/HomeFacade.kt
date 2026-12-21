package proov.domain.home.facade

import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.service.GroupService
import proov.domain.home.dto.response.OnboardingResponse
import proov.domain.home.enums.OnboardingStep
import proov.domain.home.dto.command.GetHomeCalendarCommand
import proov.domain.home.dto.response.HomeCalendarResponse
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
    // 오늘 인증 현황이다. 공약을 읽지 않고 회원의 오늘 인증만 한 번에 읽는다.
    @Transactional(readOnly = true)
    fun getTodayVerification(
        userId: String,
    ): HomeTodayVerificationResponse {
        val today = getToday(userId)
        val todayVerifications = homeService.getUserVerifications(userId, today..today)

        return HomeTodayVerificationResponse.from(today, todayVerifications)
    }

    // 날짜를 생략하면 오늘이 속한 주다. 주는 월요일부터 일요일까지로 고정한다.
    @Transactional(readOnly = true)
    fun getWeeklyAchievement(
        userId: String,
        date: LocalDate?,
    ): HomeWeeklyAchievementResponse {
        // 날짜를 보내면 오늘을 구하지 않으므로 회원 확인을 따로 한다.
        if (date != null) {
            userService.getById(userId)
        }
        val baseDate = date ?: getToday(userId)
        val week = baseDate.with(DayOfWeek.MONDAY)..baseDate.with(DayOfWeek.SUNDAY)

        return HomeWeeklyAchievementResponse.from(week, homeService.getPromises(userId, week))
    }

    // 기간의 날짜는 앱이 정해 보내며 인증의 저장된 현지 날짜와 비교하므로 시간대 변환이 없다.
    @Transactional(readOnly = true)
    fun getCalendar(
        userId: String,
        command: GetHomeCalendarCommand,
    ): HomeCalendarResponse {
        userService.getById(userId)

        val promises = homeService.getPromises(userId, command.period)
        val verifications = homeService.getVerifications(promises.map { it.promise.id }, command.period)

        return HomeCalendarResponse.from(command.period, promises, verifications)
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
            !groupService.hasOngoingGroup(userId) -> OnboardingStep.JOIN_GROUP
            !promiseService.hasPromiseInOngoingGroup(userId) -> OnboardingStep.CREATE_PROMISE
            else -> OnboardingStep.VERIFY_PROMISE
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
