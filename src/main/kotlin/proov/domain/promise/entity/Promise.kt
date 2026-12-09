package proov.domain.promise.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.CheckConstraint
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import jakarta.persistence.Version
import jakarta.validation.constraints.Pattern
import org.hibernate.annotations.SQLDelete
import org.hibernate.jdbc.Expectation
import proov.domain.promise.validation.ValidPromiseTitle
import proov.global.common.entity.BaseEntity
import proov.global.common.validation.TsidFormat
import java.text.Normalizer
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit

@Entity
@Table(
    name = Promise.TABLE_NAME,
    comment = "공약",
    indexes = [Index(columnList = "room_member_id, created_at DESC, id DESC")],
    check = [
        CheckConstraint(constraint = "weekly_target_days between ${Promise.MIN_WEEKLY_TARGET_DAYS} and ${Promise.MAX_WEEKLY_TARGET_DAYS}"),
        CheckConstraint(constraint = "daily_target_count >= ${Promise.MIN_DAILY_TARGET_COUNT}"),
        CheckConstraint(
            constraint = "(ends_on - starts_on + 1) between " +
                "(case when weekly_target_days = ${Promise.MAX_WEEKLY_TARGET_DAYS} then ${Promise.MIN_DAILY_PERIOD_DAYS} " +
                "else ${Promise.MIN_WEEKLY_PERIOD_DAYS} end) and ${Promise.MAX_PERIOD_DAYS}",
        ),
        CheckConstraint(constraint = "revision_count between 0 and ${Promise.MAX_REVISIONS}"),
    ],
)
@SQLDelete(
    sql = "UPDATE ${Promise.TABLE_NAME} SET deleted_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP, version = version + 1 WHERE id = ? AND version = ?",
    verify = Expectation.RowCount::class,
)
class Promise protected constructor(
    groupMemberId: String,
    title: String,
    weeklyTargetDays: Int,
    dailyTargetCount: Int,
    startsOn: LocalDate,
    endsOn: LocalDate,
) : BaseEntity() {
    @Id
    @Tsid
    @Column(length = 13, columnDefinition = "varchar(13)", comment = "공약 IDX")
    lateinit var id: String
        protected set

    // 참여를 참조하면 회원과 모임을 따로 중복 저장하거나 서로 다른 조합으로 갱신하지 않아도 된다.
    @field:Pattern(regexp = TsidFormat.PATTERN)
    @Column(name = "room_member_id", nullable = false, length = 13, columnDefinition = "varchar(13)", comment = "모임 참여 IDX")
    var groupMemberId: String = groupMemberId
        protected set

    @field:ValidPromiseTitle
    @Column(nullable = false, length = MAX_TITLE_STORAGE_LENGTH, comment = "공약 제목")
    var title: String = title
        protected set

    // 주 7일은 매일과 같으므로 별도 주기 타입을 중복 저장하지 않는다.
    @Column(nullable = false, comment = "주간 목표 일수")
    var weeklyTargetDays: Int = weeklyTargetDays
        protected set

    @Column(nullable = false, comment = "하루 목표 인증 횟수")
    var dailyTargetCount: Int = dailyTargetCount
        protected set

    @Column(nullable = false, comment = "공약 시작일")
    var startsOn: LocalDate = startsOn
        protected set

    @Column(nullable = false, comment = "공약 마지막 인증일")
    var endsOn: LocalDate = endsOn
        protected set

    @Column(nullable = false, comment = "공약 수정 횟수")
    var revisionCount: Int = 0
        protected set

    // 동시 수정이 횟수 제한을 덮어쓰지 않도록 낙관적 잠금을 사용한다.
    @Version
    @Column(nullable = false, comment = "공약 수정 버전")
    var version: Long = 0
        protected set

    companion object {
        const val TABLE_NAME = "pledges"

        const val MAX_TITLE_STORAGE_LENGTH = 120
        const val MIN_WEEKLY_TARGET_DAYS = 1
        const val MAX_WEEKLY_TARGET_DAYS = 7
        const val MIN_DAILY_TARGET_COUNT = 1
        const val MIN_DAILY_PERIOD_DAYS = 3
        const val MIN_WEEKLY_PERIOD_DAYS = 7
        const val MAX_PERIOD_DAYS = 84
        const val MAX_START_ADVANCE_DAYS = 30
        const val MAX_REVISIONS = 3
        private const val DEFAULT_PERIOD_WEEKS = 4L

        fun create(
            groupMemberId: String,
            title: String,
            weeklyTargetDays: Int,
            dailyTargetCount: Int,
            startsOn: LocalDate,
            endsOn: LocalDate? = null,
            today: LocalDate,
        ): Promise {
            val period = resolvePeriod(weeklyTargetDays, dailyTargetCount, startsOn, endsOn, today)

            return Promise(
                groupMemberId = groupMemberId,
                title = normalizeTitle(title),
                weeklyTargetDays = weeklyTargetDays,
                dailyTargetCount = dailyTargetCount,
                startsOn = period.start,
                endsOn = period.endInclusive,
            )
        }

        fun normalizeTitle(
            title: String,
        ): String {
            return Normalizer.normalize(
                title.trim(),
                Normalizer.Form.NFC,
            )
        }

        private fun resolvePeriod(
            weeklyTargetDays: Int,
            dailyTargetCount: Int,
            startsOn: LocalDate,
            requestedEnd: LocalDate?,
            today: LocalDate,
            existingStart: LocalDate? = null,
        ): ClosedRange<LocalDate> {
            require(weeklyTargetDays in MIN_WEEKLY_TARGET_DAYS..MAX_WEEKLY_TARGET_DAYS) { "주간 목표 일수는 1일 이상 7일까지입니다." }
            require(dailyTargetCount >= MIN_DAILY_TARGET_COUNT) { "하루 목표 인증 횟수는 양수여야 합니다." }

            val daily = weeklyTargetDays == MAX_WEEKLY_TARGET_DAYS
            val minimumDays = if (daily) {
                MIN_DAILY_PERIOD_DAYS
            } else {
                MIN_WEEKLY_PERIOD_DAYS
            }
            val endsOn = requestedEnd ?: startsOn.plusWeeks(DEFAULT_PERIOD_WEEKS).minusDays(1)
            val periodDays = ChronoUnit.DAYS.between(startsOn, endsOn) + 1
            require(periodDays in minimumDays.toLong()..MAX_PERIOD_DAYS.toLong()) { "공약 기간은 ${minimumDays}일 이상 ${MAX_PERIOD_DAYS}일 이하여야 합니다." }

            // 오늘은 호출부가 회원의 시간대로 계산한다. 이미 시작한 공약은 수정해도 기존 시작일을 유지할 수 있다.
            if (startsOn != existingStart) {
                require(startsOn in today..today.plusDays(MAX_START_ADVANCE_DAYS.toLong())) { "공약 시작일은 오늘부터 30일 이내여야 합니다." }
            }
            val remainingDays = DayOfWeek.SUNDAY.value - startsOn.dayOfWeek.value + 1
            val alreadyStarted = startsOn == existingStart && !startsOn.isAfter(today)
            if (!daily && !alreadyStarted && remainingDays < weeklyTargetDays) {
                // 첫 주에 목표를 채울 수 없으면 두 날짜를 함께 다음 주로 이동한다.
                return startsOn.plusDays(remainingDays.toLong())..endsOn.plusDays(remainingDays.toLong())
            }

            return startsOn..endsOn
        }
    }

    fun revise(
        groupMemberId: String,
        title: String,
        weeklyTargetDays: Int,
        dailyTargetCount: Int,
        startsOn: LocalDate,
        endsOn: LocalDate?,
        today: LocalDate,
    ) {
        val period = resolvePeriod(
            weeklyTargetDays,
            dailyTargetCount,
            startsOn,
            endsOn,
            today,
            this.startsOn,
        )
        val normalizedTitle = normalizeTitle(title)
        // 앱이 같은 수정을 재전송해도 수정 기회를 다시 소비하지 않는다.
        if (this.groupMemberId == groupMemberId && this.title == normalizedTitle &&
            this.weeklyTargetDays == weeklyTargetDays && this.dailyTargetCount == dailyTargetCount &&
            this.startsOn == period.start && this.endsOn == period.endInclusive
        ) {
            return
        }
        if (revisionCount >= MAX_REVISIONS) {
            throw RevisionLimitReached()
        }

        this.groupMemberId = groupMemberId
        this.title = normalizedTitle
        this.weeklyTargetDays = weeklyTargetDays
        this.dailyTargetCount = dailyTargetCount
        this.startsOn = period.start
        this.endsOn = period.endInclusive
        revisionCount++
    }

    class RevisionLimitReached : IllegalStateException("공약은 세 번까지 수정할 수 있습니다.")

    // 매주 월~일 중 공약에 포함된 날짜까지만 목표에 반영한다.
    fun targetVerificationCount(): Long {
        var weekStart = startsOn
        var targetDays = 0L
        while (!weekStart.isAfter(endsOn)) {
            val weekEnd = minOf(
                weekStart.with(DayOfWeek.SUNDAY),
                endsOn,
            )
            val daysInPromise = ChronoUnit.DAYS.between(weekStart, weekEnd) + 1
            targetDays += minOf(
                weeklyTargetDays.toLong(),
                daysInPromise,
            )
            weekStart = weekEnd.plusDays(1)
        }

        return targetDays * dailyTargetCount
    }
}
