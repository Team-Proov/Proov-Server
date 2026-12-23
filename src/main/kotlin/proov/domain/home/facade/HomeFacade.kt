package proov.domain.home.facade

import java.time.Clock
import java.time.DayOfWeek
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.home.dto.response.HomePromiseListResponse
import proov.domain.home.dto.command.GetHomePeriodCommand
import proov.domain.home.dto.response.HomeTodayVerificationResponse
import proov.domain.home.dto.response.HomeWeeklyAchievementResponse
import proov.domain.promise.service.PromiseService
import proov.domain.user.service.UserService
import proov.domain.verification.service.VerificationService

// 회원 확인과 홈 조회를 연결한다. 회원 시간대로 오늘을 정해 한 응답의 모든 집계가 같은 날짜 기준을 쓰게 한다.
@Component
class HomeFacade(
    private val userService: UserService,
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

    // 조회 기간은 앱이 정해 보낸다. 공약 카드마다 그 기간의 인증 수와 완료 여부를, 날짜마다 캘린더에 쓰는 인증 수를 함께 계산해 내려준다.
    @Transactional(readOnly = true)
    fun getPromises(
        userId: String,
        command: GetHomePeriodCommand,
    ): HomePromiseListResponse {
        userService.getById(userId)

        val promises = promiseService.getUserPromisesWithVerificationCount(userId, command.period)
        val verifications = verificationService.getVerificationLocalDates(promises.map { it.promise.id }, command.period)

        return HomePromiseListResponse.from(command.period, promises, verifications)
    }
}
