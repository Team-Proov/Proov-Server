package proov.domain.group.dto.projection

import com.querydsl.core.annotations.QueryProjection
import proov.domain.promise.entity.Promise
import proov.global.common.time.TimeZones
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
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
    val authorTimeZone: ZoneId?,
    val verificationCount: Long,

    // 조회한 회원이 이 공약에 오늘 직접 응원했는지다. 응원 여부를 묻지 않는 조회에서는 false다.
    val cheeredToday: Boolean,
) {
    fun achievementRate(): Int {
        val targetCount = Promise.targetVerificationCount(startsOn, endsOn, weeklyTargetDays, dailyTargetCount)

        return Promise.achievementRate(verificationCount, targetCount)
    }

    // 공약 기간은 작성자의 달력 날짜이므로 누가 조회하든 작성자 시간대의 오늘로 판단한다.
    // 종료일 당일까지는 인증할 수 있어 다음 날부터 끝난 공약으로 본다.
    fun isEndedAt(
        instant: Instant,
    ): Boolean {
        val authorToday = instant.atZone(authorTimeZone ?: TimeZones.DEFAULT_USER_ZONE).toLocalDate()

        return endsOn.isBefore(authorToday)
    }

    companion object {
        fun averageAchievementRate(
            promises: List<GroupPromiseAchievementProjection>,
        ): Int {
            return if (promises.isEmpty()) 0 else promises.map(GroupPromiseAchievementProjection::achievementRate).average().roundToInt()
        }
    }
}
