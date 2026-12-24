package proov.domain.home.facade

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.home.dto.command.GetHomePeriodCommand
import proov.domain.home.dto.response.HomeAchievementResponse
import proov.domain.home.dto.response.HomeTodayVerificationResponse
import proov.domain.promise.dto.PromiseVerificationHistory
import proov.domain.promise.service.PromiseService
import proov.domain.user.service.UserService
import proov.domain.verification.service.VerificationService
import java.time.Clock

// 홈 화면의 조회를 회원, 공약, 인증 서비스에 연결한다.
@Component
class HomeFacade(
    private val userService: UserService,
    private val promiseService: PromiseService,
    private val verificationService: VerificationService,
    private val clock: Clock,
) {
    // 오늘은 회원 시간대의 날짜로 정한다.
    @Transactional(readOnly = true)
    fun getTodayVerification(
        userId: String,
    ): HomeTodayVerificationResponse {
        val today = userService.getById(userId).todayAt(clock.instant())
        val verifiedPromiseCount = verificationService.countVerifiedPromisesOn(userId, today)

        return HomeTodayVerificationResponse.of(today, verifiedPromiseCount)
    }

    // 기간은 앱이 정해 보내고 인증에는 작성 당시의 날짜가 저장되어 있어 시간대를 변환하지 않는다.
    @Transactional(readOnly = true)
    fun getAchievement(
        userId: String,
        command: GetHomePeriodCommand,
    ): HomeAchievementResponse {
        userService.getById(userId)

        // 지난 기간의 달성률이 이후 인증으로 바뀌지 않게 종료일까지의 인증만 읽는다.
        val promises = promiseService.getUserPromisesInPeriod(userId, command.period)
        val promiseIds = promises.map { it.id }
        val dailyVerificationCounts = verificationService.getDailyVerificationCounts(promiseIds, command.endDate)
        val histories = PromiseVerificationHistory.listFrom(promises, dailyVerificationCounts)

        return HomeAchievementResponse.from(command.period, histories)
    }
}
