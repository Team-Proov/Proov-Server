package proov.domain.promise.dto.response

import proov.domain.promise.enums.VerificationMethod
import java.time.LocalDate

data class PromiseDetailResponse(
    val promiseId: String,
    val groupId: String,
    val groupName: String,
    val ownerNickname: String,
    val mine: Boolean,
    val title: String,
    val verificationMethods: Set<VerificationMethod>,
    val startsOn: LocalDate,
    val endsOn: LocalDate,
    val weeklyTargetDays: Int,
    val dailyTargetCount: Int,
    val revisionCount: Int,
    val verificationCount: Long,
    val targetVerificationCount: Long,
    val achievementRate: Int,
    val currentStreakDays: Int,
)
