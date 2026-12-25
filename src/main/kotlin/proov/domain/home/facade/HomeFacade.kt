package proov.domain.home.facade

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.home.dto.command.HomePeriodCommand
import proov.domain.home.dto.response.HomePeriodAchievementResponse
import proov.domain.home.dto.response.HomePromiseListResponse
import proov.domain.home.dto.response.HomeTodayVerificationResponse
import proov.domain.promise.dto.PromiseProgress
import proov.domain.promise.entity.Promise
import proov.domain.promise.service.PromiseService
import proov.domain.user.service.UserService
import proov.domain.verification.service.VerificationService
import java.time.Clock
import java.time.LocalDate

// 홈 화면의 조회를 회원, 공약, 인증 서비스에 연결한다.
@Component
class HomeFacade(
    private val userService: UserService,
    private val promiseService: PromiseService,
    private val verificationService: VerificationService,
    private val clock: Clock,
) {
    @Transactional(readOnly = true)
    fun getTodayVerification(
        userId: String,
    ): HomeTodayVerificationResponse {
        // 오늘은 회원 시간대의 날짜로 정한다.
        val user = userService.getById(userId)
        val today = user.localDateAt(clock.instant())
        val promises = promiseService.getUserPromisesInPeriod(userId, today, today).map { it.promise }
        val promiseProgresses = getPromiseProgressesUntil(promises, today)

        return HomeTodayVerificationResponse.of(today, promiseProgresses)
    }

    // 기간은 앱이 정해 보내고 인증에는 작성 당시의 날짜가 저장되어 있어 시간대를 변환하지 않는다.
    @Transactional(readOnly = true)
    fun getPeriodAchievement(
        userId: String,
        command: HomePeriodCommand,
    ): HomePeriodAchievementResponse {
        // 탈퇴했거나 없는 회원의 토큰으로는 조회하지 않는다.
        userService.getById(userId)

        val promisesWithGroup = promiseService.getUserPromisesInPeriod(userId, command.startDate, command.endDate)
        val promises = promisesWithGroup.map { it.promise }
        val promiseProgresses = getPromiseProgressesUntil(promises, command.endDate)

        return HomePeriodAchievementResponse.of(command.startDate, command.endDate, promiseProgresses)
    }

    @Transactional(readOnly = true)
    fun getPromises(
        userId: String,
        command: HomePeriodCommand,
    ): HomePromiseListResponse {
        // 탈퇴했거나 없는 회원의 토큰으로는 조회하지 않는다.
        userService.getById(userId)

        val promisesWithGroup = promiseService.getUserPromisesInPeriod(userId, command.startDate, command.endDate)
        val promises = promisesWithGroup.map { it.promise }
        val promiseProgresses = getPromiseProgressesUntil(promises, command.endDate)

        return HomePromiseListResponse.of(command.startDate, command.endDate, promisesWithGroup, promiseProgresses)
    }

    // 지난 기간의 달성률이 이후 인증으로 바뀌지 않게 종료일까지의 인증만 센다.
    private fun getPromiseProgressesUntil(
        promises: List<Promise>,
        endDate: LocalDate,
    ): List<PromiseProgress> {
        val promiseIds = promises.map { it.id }
        val dailyVerificationCounts = verificationService.countDailyVerificationsUntil(promiseIds, endDate)

        return PromiseProgress.listFrom(promises, dailyVerificationCounts)
    }
}
