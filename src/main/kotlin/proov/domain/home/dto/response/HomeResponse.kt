package proov.domain.home.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import java.time.LocalDate
import kotlin.math.roundToInt
import proov.domain.home.dto.projection.HomePromiseProjection
import proov.domain.home.dto.projection.HomeVerificationProjection
import proov.domain.home.enums.OnboardingStep

// 홈 화면 한 장에 필요한 값을 한 번에 담는다. 날짜와 집계는 모두 회원 시간대 기준이다.
class HomeResponse private constructor(
    @field:Schema(description = "회원 시간대 기준 오늘 날짜")
    val today: LocalDate,

    @field:Schema(description = "오늘 올린 인증 수. 한 공약에 두 번 올리면 2")
    val todayVerificationCount: Int,

    @field:Schema(description = "이번 주(월요일~일요일)에 기간이 걸치는 내 공약들의 달성률 평균. 반올림한 정수이며 대상 공약이 없으면 0")
    val weeklyAverageAchievementRate: Int,

    @field:Schema(description = "이번 주 월요일부터 일요일까지 고정 순서의 일곱 칸")
    val calendar: List<CalendarDay>,

    @field:Schema(description = "모임 참여, 공약 만들기, 첫 인증을 모두 마쳤는지 여부")
    val onboardingCompleted: Boolean,

    @field:Schema(description = "이어서 안내할 온보딩 단계. 온보딩을 마쳤으면 null")
    val nextOnboardingStep: OnboardingStep?,

    @field:Schema(description = "오늘이 공약 기간 안인 내 공약. 최근에 만들거나 참가한 모임의 공약부터, 같은 모임 안에서는 최근에 만든 공약부터 정렬")
    val promises: List<PromiseItem>,
) {
    companion object {
        fun from(
            today: LocalDate,
            thisWeek: ClosedRange<LocalDate>,
            weeklyPromises: List<HomePromiseProjection>,
            weeklyVerifications: List<HomeVerificationProjection>,
            onboardingCompleted: Boolean,
            nextOnboardingStep: OnboardingStep?,
        ): HomeResponse {
            // 한 번 읽은 주간 인증으로 오늘 카드와 캘린더를 함께 만든다.
            val verificationsByDate = weeklyVerifications.groupBy { it.verificationDate }
            val todayVerifications = verificationsByDate[today].orEmpty()
            val countsByPromise = todayVerifications.groupingBy { it.promiseId }.eachCount()
            val calendar = thisWeek.start.datesUntil(thisWeek.endInclusive.plusDays(1)).map { date ->
                CalendarDay.of(date, verificationsByDate[date].orEmpty(), weeklyPromises)
            }.toList()
            val promises = weeklyPromises.filter { it.isOngoingOn(today) }.map {
                PromiseItem.from(it, countsByPromise[it.promise.id] ?: 0)
            }
            val averageRate = if (weeklyPromises.isEmpty()) 0 else weeklyPromises.map(HomePromiseProjection::achievementRate).average().roundToInt()

            return HomeResponse(
                today = today,
                todayVerificationCount = todayVerifications.size,
                weeklyAverageAchievementRate = averageRate,
                calendar = calendar,
                onboardingCompleted = onboardingCompleted,
                nextOnboardingStep = nextOnboardingStep,
                promises = promises,
            )
        }
    }

    // 홈의 내 공약 카드 한 장이다. 앱은 isCompletedToday로 전체, 인증 전, 완료 탭을 나누고 탭 제목의 개수는 목록에서 센다.
    class PromiseItem private constructor(
        val promiseId: String,
        val promiseTitle: String,
        val groupId: String,
        val groupName: String,
        val weeklyTargetDays: Int,
        val dailyTargetCount: Int,

        @field:Schema(description = "오늘 이 공약에 올린 인증 수")
        val todayVerificationCount: Int,

        @field:Schema(description = "누적 인증 수 / 전체 목표 수를 반올림한 정수 백분율. 최대 100")
        val achievementRate: Int,

        @field:Schema(description = "오늘 인증 수가 하루 목표 횟수 이상인지 여부. false면 인증 전, true면 완료 탭에 표시")
        val isCompletedToday: Boolean,
    ) {
        companion object {
            fun from(
                homePromise: HomePromiseProjection,
                todayVerificationCount: Int,
            ): PromiseItem {
                val promise = homePromise.promise

                // 하루 목표를 모두 채워야 완료다. 하루 두 번 목표에서 한 번만 인증했다면 아직 인증할 것이 남아 인증 전으로 둔다.
                val isCompletedToday = todayVerificationCount >= promise.dailyTargetCount

                return PromiseItem(
                    promiseId = promise.id,
                    promiseTitle = promise.title,
                    groupId = homePromise.groupId,
                    groupName = homePromise.groupName,
                    weeklyTargetDays = promise.weeklyTargetDays,
                    dailyTargetCount = promise.dailyTargetCount,
                    todayVerificationCount = todayVerificationCount,
                    achievementRate = homePromise.achievementRate(),
                    isCompletedToday = isCompletedToday,
                )
            }
        }
    }

    // 주간 캘린더의 하루 한 칸이다. 색상 단계는 서버가 정하지 않고 앱이 아래 세 값으로 계산한다.
    class CalendarDay private constructor(
        val date: LocalDate,

        @field:Schema(description = "그날 올린 인증 수. 한 공약에 두 번 올리면 2")
        val verificationCount: Int,

        @field:Schema(description = "그날 한 번 이상 인증한 공약 수")
        val verifiedPromiseCount: Int,

        @field:Schema(description = "그날이 공약 기간에 포함된 내 공약 수")
        val ongoingPromiseCount: Int,
    ) {
        companion object {
            fun of(
                date: LocalDate,
                verifications: List<HomeVerificationProjection>,
                weeklyPromises: List<HomePromiseProjection>,
            ): CalendarDay {
                return CalendarDay(
                    date = date,
                    verificationCount = verifications.size,
                    verifiedPromiseCount = verifications.distinctBy { it.promiseId }.size,
                    ongoingPromiseCount = weeklyPromises.count { it.isOngoingOn(date) },
                )
            }
        }
    }
}
