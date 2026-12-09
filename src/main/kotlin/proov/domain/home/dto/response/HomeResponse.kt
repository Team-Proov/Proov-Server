package proov.domain.home.dto.response

import java.time.LocalDate

data class HomeResponse(
    val today: LocalDate,

    val onboardingCompleted: Boolean,

    val promises: List<HomePromiseResponse>,
)

data class HomePromiseResponse(
    val promiseId: String,

    val groupId: String,

    val groupName: String,

    val title: String,

    val startsOn: LocalDate,

    val endsOn: LocalDate,

    val weeklyTargetDays: Int,

    val dailyTargetCount: Int,

    val todayVerificationCount: Long,

    val verificationCount: Long,

    val targetVerificationCount: Long,

    val achievementRate: Int,

    val currentStreakDays: Int,
)
