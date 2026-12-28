package proov.domain.home.facade

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.service.GroupService
import proov.domain.home.dto.command.HomePeriodCommand
import proov.domain.home.dto.response.HomeAverageAchievementResponse
import proov.domain.home.dto.response.HomeTodayVerificationResponse
import proov.domain.home.dto.response.OnboardingResponse
import proov.domain.home.enums.OnboardingStep
import proov.domain.promise.service.PromiseService
import proov.domain.user.service.UserService
import proov.domain.verification.service.VerificationService
import java.time.Clock

// 홈 화면의 조회를 회원, 모임, 공약, 인증 서비스에 연결한다.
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
        // 회원을 조회하는 사이 자정이 지나도 날짜가 바뀌지 않게 요청을 받은 시각을 먼저 잡아 둔다.
        val requestedAt = clock.instant()
        val user = userService.getById(userId)

        // 오늘은 서버가 아니라 회원이 있는 곳의 날짜다. 같은 시각에도 서울 회원과 뉴욕 회원의 오늘이 다를 수 있다.
        val todayInUserTimeZone = user.toUserLocalDate(requestedAt)
        val verifiedPromiseCount = promiseService.countDailyTargetMetPromises(userId, todayInUserTimeZone)

        return HomeTodayVerificationResponse.of(todayInUserTimeZone, verifiedPromiseCount)
    }

    // 기간은 앱이 정해 보내고 인증에는 작성 당시의 날짜가 저장되어 있어 시간대를 변환하지 않는다.
    @Transactional(readOnly = true)
    fun getAverageAchievement(
        userId: String,
        command: HomePeriodCommand,
    ): HomeAverageAchievementResponse {
        // 탈퇴했거나 없는 회원의 토큰으로는 조회하지 않는다.
        userService.getById(userId)

        // 진행 중인 모임의 내 공약 가운데 조회 기간에 하루라도 진행하는 공약을 고른다.
        val promises = promiseService.getUserPromisesInPeriod(userId, command.startDate, command.endDate)

        // 고른 공약마다 조회 기간의 인증을 날짜별로 센다. 인증이 없는 공약도 0%로 평균에 들어가도록 남긴다.
        val promiseAchievements = verificationService.getPromiseAchievementsInPeriod(promises, command.startDate, command.endDate)

        // 공약별 달성률을 구해 평균 낸다. 공약이 없으면 0이다.
        return HomeAverageAchievementResponse.of(command.startDate, command.endDate, promiseAchievements)
    }

    @Transactional(readOnly = true)
    fun getOnboarding(
        userId: String,
    ): OnboardingResponse {
        val user = userService.getById(userId)

        // 한 번 마친 단계는 다시 안내하지 않는다. 그래서 지금 상태가 아니라 모임에 들어가고 공약을 만든 이력을 본다.
        val nextOnboardingStep = when {
            user.onboardingCompleted -> null
            !groupService.hasEverJoinedGroup(userId) -> OnboardingStep.JOIN_OR_CREATE_GROUP
            !promiseService.hasEverCreatedPromise(userId) -> OnboardingStep.CREATE_FIRST_PROMISE
            else -> OnboardingStep.MAKE_FIRST_VERIFICATION
        }

        return OnboardingResponse.of(nextOnboardingStep)
    }
}
