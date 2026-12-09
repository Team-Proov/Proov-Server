package proov.domain.promise.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import jakarta.persistence.Version
import org.hibernate.annotations.SQLDelete
import org.hibernate.jdbc.Expectation
import proov.global.common.entity.BaseEntity
import proov.global.common.validation.ValidDisplayName
import java.text.Normalizer
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit

// 생성·수정 규칙을 우회하지 않도록 팩터리로 생성한다. JPA의 기본 생성자는 kotlin-jpa가 만든다.
@Entity
@Table(
    name = "promises",
    comment = "공약",
    indexes = [Index(columnList = "group_member_id, created_at DESC, id DESC")],
)
// 삭제 SQL도 읽었던 버전과 일치해야 한 행을 바꾼다. 0행이면 동시 변경 충돌로 처리한다.
@SQLDelete(
    sql = "UPDATE promises SET deleted_at = statement_timestamp(), updated_at = statement_timestamp(), version = version + 1 WHERE id = ? AND version = ?",
    verify = Expectation.RowCount::class,
)
class Promise private constructor(
    groupMemberId: String,
    title: String,
    weeklyTargetDays: Int,
    dailyTargetCount: Int,
    startsOn: LocalDate,
    endsOn: LocalDate,
) : BaseEntity() {
    @Id
    @Tsid
    @Column(
        length = 13,
        comment = "공약 IDX",
    )
    lateinit var id: String
        protected set

    // 참여를 참조하면 회원과 모임을 따로 중복 저장하거나 서로 다른 조합으로 갱신하지 않아도 된다.
    @Column(
        nullable = false,
        length = 13,
        comment = "모임 참여 IDX",
    )
    var groupMemberId: String = groupMemberId
        protected set

    @field:ValidDisplayName
    @Column(
        nullable = false,
        length = 120,
        comment = "공약 제목",
    )
    var title: String = title
        protected set

    // 주 7일은 매일과 같으므로 별도 주기 타입을 중복 저장하지 않는다.
    @Column(
        nullable = false,
        comment = "주간 목표 일수",
    )
    var weeklyTargetDays: Int = weeklyTargetDays
        protected set

    @Column(
        nullable = false,
        comment = "하루 목표 인증 횟수",
    )
    var dailyTargetCount: Int = dailyTargetCount
        protected set

    @Column(
        nullable = false,
        comment = "공약 시작일",
    )
    var startsOn: LocalDate = startsOn
        protected set

    @Column(
        nullable = false,
        comment = "공약 마지막 인증일",
    )
    var endsOn: LocalDate = endsOn
        protected set

    @Column(
        nullable = false,
        comment = "공약 수정 횟수",
    )
    var revisionCount: Int = 0
        protected set

    // 같은 버전을 읽은 두 요청 중 먼저 저장한 요청만 성공한다. 나중 요청은 변경을 덮어쓰지 않는다.
    @Version
    @Column(
        nullable = false,
        comment = "공약 수정 버전",
    )
    var version: Long = 0
        protected set

    // 입력 검증과 날짜 계산을 모두 마친 뒤 상태를 바꿔, 검증 실패 시 일부 값만 수정되지 않게 한다.
    fun revise(
        groupMemberId: String,
        title: String,
        weeklyTargetDays: Int,
        dailyTargetCount: Int,
        startsOn: LocalDate,
        endsOn: LocalDate,
        today: LocalDate,
    ) {
        check(revisionCount < MAX_REVISIONS) { "공약은 세 번까지 수정할 수 있습니다." }
        val period = resolvePeriod(
            weeklyTargetDays = weeklyTargetDays,
            dailyTargetCount = dailyTargetCount,
            startsOn = startsOn,
            endsOn = endsOn,
            today = today,
            existingStart = this.startsOn,
        )
        val normalizedTitle = normalizeTitle(title)

        this.groupMemberId = groupMemberId
        this.title = normalizedTitle
        this.weeklyTargetDays = weeklyTargetDays
        this.dailyTargetCount = dailyTargetCount
        this.startsOn = period.start
        this.endsOn = period.endInclusive
        revisionCount++
    }

    companion object {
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
            endsOn: LocalDate = startsOn.plusWeeks(DEFAULT_PERIOD_WEEKS).minusDays(1),
            today: LocalDate,
        ): Promise {
            val period = resolvePeriod(
                weeklyTargetDays = weeklyTargetDays,
                dailyTargetCount = dailyTargetCount,
                startsOn = startsOn,
                endsOn = endsOn,
                today = today,
            )

            return Promise(
                groupMemberId = groupMemberId,
                title = normalizeTitle(title),
                weeklyTargetDays = weeklyTargetDays,
                dailyTargetCount = dailyTargetCount,
                startsOn = period.start,
                endsOn = period.endInclusive,
            )
        }

        private fun normalizeTitle(title: String): String {
            return Normalizer.normalize(
                title.trim(),
                Normalizer.Form.NFC,
            )
        }

        // 기간·목표의 유효성을 확인하고, 첫 주 목표를 채울 수 없으면 기간 전체를 다음 월요일로 옮긴다.
        // 회원 시간대의 오늘과 참여 권한은 서비스가 결정해 전달한다.
        private fun resolvePeriod(
            weeklyTargetDays: Int,
            dailyTargetCount: Int,
            startsOn: LocalDate,
            endsOn: LocalDate,
            today: LocalDate,
            existingStart: LocalDate? = null,
        ): ClosedRange<LocalDate> {
            require(weeklyTargetDays in MIN_WEEKLY_TARGET_DAYS..MAX_WEEKLY_TARGET_DAYS) { "주간 목표 일수는 1일 이상 7일까지입니다." }
            require(dailyTargetCount >= MIN_DAILY_TARGET_COUNT) { "하루 목표 인증 횟수는 양수여야 합니다." }

            val isDailyTarget = weeklyTargetDays == MAX_WEEKLY_TARGET_DAYS
            val minimumDays = if (isDailyTarget) {
                MIN_DAILY_PERIOD_DAYS
            } else {
                MIN_WEEKLY_PERIOD_DAYS
            }
            val periodDays = ChronoUnit.DAYS.between(
                startsOn,
                endsOn,
            ) + 1
            require(periodDays in minimumDays.toLong()..MAX_PERIOD_DAYS.toLong()) { "공약 기간은 ${minimumDays}일 이상 ${MAX_PERIOD_DAYS}일 이하여야 합니다." }

            // 이미 시작한 공약의 시작일을 그대로 두는 수정은 과거 날짜여도 허용한다.
            if (startsOn != existingStart) {
                require(startsOn in today..today.plusDays(MAX_START_ADVANCE_DAYS.toLong())) { "공약 시작일은 오늘부터 30일 이내여야 합니다." }
            }
            val daysUntilNextMonday = DayOfWeek.SUNDAY.value - startsOn.dayOfWeek.value + 1L
            val keepsStartedPeriod = startsOn == existingStart && !startsOn.isAfter(today)

            // 진행 중인 기간은 뒤로 밀지 않는다. 새 주간 공약만 시작일과 종료일을 함께 보정한다.
            if (!isDailyTarget && !keepsStartedPeriod && daysUntilNextMonday < weeklyTargetDays) {
                return startsOn.plusDays(daysUntilNextMonday)..endsOn.plusDays(daysUntilNextMonday)
            }

            return startsOn..endsOn
        }
    }
}
