package proov.domain.home.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import proov.domain.home.dto.response.HomeCalendarDay
import proov.domain.home.dto.response.HomeOnboardingStep
import proov.domain.home.dto.response.HomePromiseResponse
import proov.domain.home.dto.response.HomePromiseTabCounts
import proov.domain.home.dto.response.HomeResponse
import proov.domain.promise.entity.Promise
import proov.domain.promise.repository.PromiseActivity
import proov.domain.promise.repository.PromiseRepository
import proov.domain.user.entity.User
import proov.domain.user.repository.UserRepository
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate
import kotlin.math.roundToInt

@Service
class HomeService(
    private val userRepository: UserRepository,
    private val promiseRepository: PromiseRepository,
    private val clock: Clock,
) {
    // 조회 사이에 모임 탈퇴나 인증 추가가 겹쳐도 같은 스냅샷의 공약과 실적을 표시한다.
    @Transactional(
        readOnly = true,
        isolation = Isolation.REPEATABLE_READ,
    )
    fun getHome(
        userId: String,
    ): HomeResponse {
        val member = userRepository.findById(userId).orElseThrow { CustomException(ErrorCode.RESOURCE_NOT_FOUND) }
        val zone = member.timeZone ?: User.DEFAULT_TIME_ZONE
        val today = LocalDate.now(clock.withZone(zone))
        val promises = promiseRepository.findHomePromises(userId)
        val activityByPromise = promiseRepository.summarizeActivities(
            promises.map { it.promise.id },
            zone,
            today,
        )
        val cards = promises.map { row ->
            val promise = row.promise
            val activity = activityByPromise[promise.id] ?: PromiseActivity()
            val target = promise.targetVerificationCount()
            HomePromiseResponse(
                promiseId = promise.id,
                groupId = row.groupId,
                groupName = row.groupName,
                title = promise.title,
                startsOn = promise.startsOn,
                endsOn = promise.endsOn,
                verificationMethods = promise.verificationMode.methods,
                weeklyTargetDays = promise.weeklyTargetDays,
                dailyTargetCount = promise.dailyTargetCount,
                todayVerificationCount = activity.todayVerificationCount,
                verificationCount = activity.verificationCount,
                targetVerificationCount = target,
                achievementRate = Promise.achievementRate(activity.verificationCount, target),
                currentStreakDays = activity.currentStreakDays,
            )
        }

        val monday = today.with(DayOfWeek.MONDAY)
        val sunday = today.with(DayOfWeek.SUNDAY)
        val weekCards = cards.filter { it.startsOn <= sunday && it.endsOn >= monday }
        val calendar = (0..6).map { offset ->
            val date = monday.plusDays(offset.toLong())
            val ongoing = weekCards.filter { date in it.startsOn..it.endsOn }
            val counts = ongoing.map { activityByPromise[it.promiseId]?.verificationCountsThisWeek?.get(offset) ?: 0L }
            HomeCalendarDay(
                date = date,
                verificationCount = counts.sum(),
                verifiedPromiseCount = counts.count { it > 0 },
                ongoingPromiseCount = ongoing.size,
            )
        }
        val todayCards = weekCards.filter { today in it.startsOn..it.endsOn }
        val verifiedCount = todayCards.count { it.todayVerificationCount > 0 }
        val weeklyAverage = if (weekCards.isEmpty()) {
            0
        } else {
            weekCards.map { it.achievementRate }.average().roundToInt()
        }
        val nextStep = when {
            member.onboardingCompleted -> null
            cards.isNotEmpty() -> HomeOnboardingStep.VERIFY_PROMISE
            promiseRepository.hasOpenGroup(userId) -> HomeOnboardingStep.CREATE_PROMISE
            else -> HomeOnboardingStep.JOIN_GROUP
        }

        return HomeResponse(
            today = today,
            onboardingCompleted = member.onboardingCompleted,
            nextOnboardingStep = nextStep,
            weeklyAverageAchievementRate = weeklyAverage,
            todayVerificationCount = calendar[today.dayOfWeek.value - 1].verificationCount,
            calendar = calendar,
            tabCounts = HomePromiseTabCounts(
                all = todayCards.size,
                pending = todayCards.size - verifiedCount,
                verified = verifiedCount,
            ),
            promises = todayCards,
        )
    }
}
