package proov.domain.home.facade

import java.time.Clock
import java.time.DayOfWeek
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.home.dto.response.HomeResponse
import proov.domain.home.service.HomeService
import proov.domain.user.service.UserService
import proov.global.common.time.TimeZones

// 회원 확인과 홈 조회를 연결한다. 회원 시간대로 오늘과 이번 주를 정해 홈의 모든 집계가 같은 날짜 기준을 쓰게 한다.
@Component
class HomeFacade(
    private val userService: UserService,
    private val homeService: HomeService,
    private val clock: Clock,
) {
    @Transactional(readOnly = true)
    fun getHome(
        userId: String,
    ): HomeResponse {
        // 여러 조회를 거치는 사이 자정이 지나도 이 요청의 오늘과 이번 주는 진입한 시각으로 한 번만 정한다.
        val requestedAt = clock.instant()
        val user = userService.getById(userId)
        val timeZone = user.timeZone ?: TimeZones.DEFAULT_USER_ZONE
        val today = requestedAt.atZone(timeZone).toLocalDate()

        // 캘린더가 월요일부터 일요일까지 고정이므로 이번 주도 오늘이 속한 월요일부터 일요일까지로 잡는다.
        val thisWeek = today.with(DayOfWeek.MONDAY)..today.with(DayOfWeek.SUNDAY)

        val promises = homeService.getWeeklyPromises(userId, thisWeek)
        val verifications = homeService.getWeeklyVerifications(promises.map { it.promise.id }, thisWeek)
        val nextOnboardingStep = homeService.getNextOnboardingStep(userId, user.onboardingCompleted)

        return HomeResponse.from(today, thisWeek, promises, verifications, user.onboardingCompleted, nextOnboardingStep)
    }
}
