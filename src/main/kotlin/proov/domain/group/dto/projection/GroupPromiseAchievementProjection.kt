package proov.domain.group.dto.projection

import com.querydsl.core.annotations.QueryProjection
import proov.domain.promise.entity.Promise
import java.time.LocalDate
import kotlin.math.roundToInt

// 공약 카드와 모임 평균 달성률에 필요한 값만 읽는다. 공약 엔티티 전체를 영속성 컨텍스트에 올리지 않는다.
data class GroupPromiseAchievementProjection(
    val groupId: String,
    val promiseId: String,
    val groupMemberId: String,
    val promiseTitle: String,
    val weeklyTargetDays: Int,
    val dailyTargetCount: Int,
    val startsOn: LocalDate,
    val endsOn: LocalDate,
    val authorNickname: String,

    // 달성률에 넣는 인증 수다. 하루 목표와 주간 목표까지만 센 수로, GroupService가 날짜별 인증 수를 읽어 채운다.
    val achievedVerificationCount: Long,

    // 조회한 회원이 이 공약에 오늘 직접 응원했는지다. 응원 여부를 묻지 않는 조회에서는 false다.
    val cheeredToday: Boolean,
) {
    // 저장소 조회는 공약 정보와 응원 여부만 읽는다. 인증은 GroupService가 날짜별로 따로 읽어 상한을 적용하므로 여기서는 0으로 둔다.
    @QueryProjection
    constructor(
        groupId: String,
        promiseId: String,
        groupMemberId: String,
        promiseTitle: String,
        weeklyTargetDays: Int,
        dailyTargetCount: Int,
        startsOn: LocalDate,
        endsOn: LocalDate,
        authorNickname: String,
        cheeredToday: Boolean,
    ) : this(
        groupId,
        promiseId,
        groupMemberId,
        promiseTitle,
        weeklyTargetDays,
        dailyTargetCount,
        startsOn,
        endsOn,
        authorNickname,
        0L,
        cheeredToday,
    )

    fun achievementRate(): Int {
        val targetCount = Promise.targetVerificationCount(startsOn, endsOn, weeklyTargetDays, dailyTargetCount)

        return Promise.achievementRate(achievedVerificationCount, targetCount)
    }

    companion object {
        fun averageAchievementRate(
            promises: List<GroupPromiseAchievementProjection>,
        ): Int {
            return if (promises.isEmpty()) 0 else promises.map(GroupPromiseAchievementProjection::achievementRate).average().roundToInt()
        }
    }
}
