package proov.domain.home.dto.response

import proov.domain.promise.enums.VerificationMethod
import java.time.LocalDate

data class HomeResponse(
    val today: LocalDate,
    val onboardingCompleted: Boolean,
    val nextOnboardingStep: HomeOnboardingStep?,
    val weeklyAverageAchievementRate: Int,
    val todayVerificationCount: Long,
    val calendar: List<HomeCalendarDay>,
    val tabCounts: HomePromiseTabCounts,
    val promises: List<HomePromiseResponse>,
)

enum class HomeOnboardingStep { JOIN_GROUP, CREATE_PROMISE, VERIFY_PROMISE }

data class HomePromiseTabCounts(
    val all: Int,
    val pending: Int,
    val verified: Int,
)

data class HomeCalendarDay(
    val date: LocalDate,
    val verificationCount: Long,
    val verifiedPromiseCount: Int,
    val ongoingPromiseCount: Int,
)

data class HomePromiseResponse(
    val promiseId: String,
    val groupId: String,
    val groupName: String,
    val title: String,
    val startsOn: LocalDate,
    val endsOn: LocalDate,
    val verificationMethods: Set<VerificationMethod>,
    val weeklyTargetDays: Int,
    val dailyTargetCount: Int,
    val todayVerificationCount: Long,
    val verificationCount: Long,
    val targetVerificationCount: Long,
    val achievementRate: Int,
    val currentStreakDays: Int,
)
