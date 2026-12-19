package proov.domain.group.dto.projection

import com.querydsl.core.annotations.QueryProjection
import proov.domain.promise.entity.Promise
import java.time.LocalDate
import kotlin.math.roundToInt

// 공약 카드와 모임 평균 달성률에 필요한 값만 읽는다. 공약 엔티티 전체를 영속성 컨텍스트에 올리지 않는다.
data class GroupPromiseAchievementProjection @QueryProjection constructor(
    val groupId: String,
    val promiseId: String,
    val groupMemberId: String,
    val promiseTitle: String,
    val weeklyTargetDays: Int,
    val dailyTargetCount: Int,
    val startsOn: LocalDate,
    val endsOn: LocalDate,
    val authorNickname: String,
    val verificationCount: Long,

    // 조회한 회원이 이 공약에 오늘 직접 응원했는지다. 응원 여부를 묻지 않는 조회에서는 false다.
    val cheeredToday: Boolean,
) {
    fun achievementRate(): Int {
        val targetCount = Promise.targetVerificationCount(startsOn, endsOn, weeklyTargetDays, dailyTargetCount)

        return Promise.achievementRate(verificationCount, targetCount)
    }

    companion object {
        fun averageAchievementRate(
            promises: List<GroupPromiseAchievementProjection>,
        ): Int {
            if (promises.isEmpty()) {
                return 0
            }

            return promises.map(GroupPromiseAchievementProjection::achievementRate).average().roundToInt()
        }
    }
}
