package proov.domain.home.facade

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.service.GroupService
import proov.domain.home.dto.command.HomePeriodCommand
import proov.domain.home.dto.response.HomePeriodAchievementResponse
import proov.domain.home.dto.response.HomeTodayVerificationResponse
import proov.domain.home.dto.response.OnboardingResponse
import proov.domain.home.enums.OnboardingStep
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
    private val groupService: GroupService,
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
        val promises = promiseService.getUserPromisesInPeriod(userId, today, today)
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

        val promises = promiseService.getUserPromisesInPeriod(userId, command.startDate, command.endDate)
        val promiseProgresses = getPromiseProgressesUntil(promises, command.endDate)

        return HomePeriodAchievementResponse.of(command.startDate, command.endDate, promiseProgresses)
    }

    // 홈 온보딩 상태 조회 API에서 쓴다. 회원의 온보딩 완료 여부, 모임 참여 이력과 공약 상태로 이어서 안내할 단계를 정한다.
    @Transactional(readOnly = true)
    fun getOnboarding(
        userId: String,
    ): OnboardingResponse {
        val user = userService.getById(userId)

        // 첫 인증으로 온보딩을 마친 회원에게는 이후 모임을 나가거나 공약이 끝나도 다시 안내하지 않는다.
        if (user.onboardingCompleted) {
            return OnboardingResponse.completed()
        }

        // 모임 단계도 모임을 한 번이라도 만들거나 들어가면 마친 것으로 본다. 이후 모임을 나가거나 내보내지거나
        // 모임이 끝나 진행 중인 모임이 없어도 모임 단계로 되돌리지 않고 공약 만들기 단계부터 안내한다.
        if (!groupService.hasEverJoinedGroup(userId)) {
            return OnboardingResponse.of(OnboardingStep.JOIN_OR_CREATE_GROUP)
        }

        // 기간이 끝난 공약에는 인증할 수 없으므로 회원 시간대의 오늘까지 기간이 남은 공약만 만든 공약으로 센다.
        val today = user.localDateAt(clock.instant())
        val verificationPromiseId = promiseService.findFirstVerificationPromiseId(userId, today)
        if (verificationPromiseId == null) {
            return OnboardingResponse.of(OnboardingStep.CREATE_FIRST_PROMISE)
        }

        return OnboardingResponse.of(OnboardingStep.MAKE_FIRST_VERIFICATION, verificationPromiseId)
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
