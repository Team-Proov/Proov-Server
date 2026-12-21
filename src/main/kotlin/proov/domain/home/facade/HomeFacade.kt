package proov.domain.home.facade

import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.home.dto.response.HomeTodayVerificationResponse
import proov.domain.home.dto.response.HomeWeeklyAchievementResponse
import proov.domain.home.service.HomeService
import proov.domain.user.service.UserService
import proov.global.common.time.TimeZones

// 회원 확인과 홈 조회를 연결한다. 회원 시간대로 오늘을 정해 한 응답의 모든 집계가 같은 날짜 기준을 쓰게 한다.
@Component
class HomeFacade(
    private val userService: UserService,
    private val homeService: HomeService,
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

    // 이번 주는 회원 시간대의 오늘이 속한 월요일부터 일요일까지로 고정한다.
    @Transactional(readOnly = true)
    fun getWeeklyAchievement(
        userId: String,
    ): HomeWeeklyAchievementResponse {
        val today = getToday(userId)
        val thisWeek = today.with(DayOfWeek.MONDAY)..today.with(DayOfWeek.SUNDAY)

        return HomeWeeklyAchievementResponse.from(thisWeek, homeService.getPromises(userId, thisWeek))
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
