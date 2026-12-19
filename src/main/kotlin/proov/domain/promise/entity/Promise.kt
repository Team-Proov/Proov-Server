package proov.domain.promise.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.CollectionTable
import jakarta.persistence.Column
import jakarta.persistence.ElementCollection
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.JoinColumn
import jakarta.persistence.Table
import jakarta.persistence.Version
import org.hibernate.annotations.SQLDelete
import org.hibernate.jdbc.Expectation
import proov.domain.promise.enums.VerificationMethod
import proov.global.common.entity.BaseEntity
import proov.global.common.validation.DisplayNamePolicy
import proov.global.common.validation.ValidDisplayName
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

// 생성과 수정 규칙을 우회하지 않도록 팩터리로 생성한다. JPA 기본 생성자는 kotlin-jpa가 만든다.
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
    verificationMethods: Set<VerificationMethod>,
) : BaseEntity() {
    // 저장할 때 Hibernate가 ID를 채운다. 외부에서는 읽기만 허용하고 임의 변경은 막는다.
    @Id
    @Tsid
    @Column(length = 13, columnDefinition = "varchar(13)", comment = "공약 IDX")
    lateinit var id: String
        protected set

    // 참여를 참조하면 회원과 모임을 따로 중복 저장하거나 서로 다른 조합으로 갱신하지 않아도 된다.
    @Column(nullable = false, length = 13, updatable = false, comment = "모임 참여 IDX")
    val groupMemberId: String = groupMemberId

    @field:ValidDisplayName
    @Column(nullable = false, length = MAX_TITLE_STORAGE_LENGTH, comment = "공약 제목")
    var title: String = title
        protected set

    // TEXT와 PHOTO를 중복 없이 함께 선택할 수 있다. 조합마다 별도 enum 값을 만들지 않는다.
    @ElementCollection
    @CollectionTable(
        name = "promise_verification_methods",
        joinColumns = [JoinColumn(name = "promise_id")],
    )
    @Enumerated(EnumType.STRING)
    @Column(name = "method", nullable = false, length = 5, comment = "공약 인증 방식")
    var verificationMethods: Set<VerificationMethod> = verificationMethods.toSet()
        protected set

    // 주 7일은 매일과 같으므로 별도 주기 타입을 중복 저장하지 않는다.
    @Column(nullable = false, comment = "주간 목표 일수")
    var weeklyTargetDays: Int = weeklyTargetDays
        protected set

    @Column(nullable = false, comment = "하루 목표 인증 횟수")
    var dailyTargetCount: Int = dailyTargetCount
        protected set

    @Column(nullable = false, updatable = false, comment = "공약 시작일")
    val startsOn: LocalDate = startsOn

    @Column(nullable = false, comment = "공약 마지막 인증일")
    var endsOn: LocalDate = endsOn
        protected set

    @Column(nullable = false, comment = "공약 수정 횟수")
    var revisionCount: Int = 0
        protected set

    // 같은 버전을 읽은 두 요청이 서로의 변경을 덮어쓰지 못하게 한다.
    @Version
    @Column(nullable = false, comment = "공약 수정 버전")
    var version: Long = 0
        protected set

    companion object {
        const val MAX_TITLE_STORAGE_LENGTH = DisplayNamePolicy.MAX_STORAGE_LENGTH
        const val MIN_WEEKLY_TARGET_DAYS = 1
        const val MAX_WEEKLY_TARGET_DAYS = 7
        const val MIN_DAILY_TARGET_COUNT = 1
        const val MAX_DAILY_TARGET_COUNT = 10
        const val MIN_DAILY_PERIOD_DAYS = 3
        const val MIN_WEEKLY_PERIOD_DAYS = 7
        const val MAX_PERIOD_DAYS = 84
        const val MAX_START_ADVANCE_DAYS = 30
        const val MAX_REVISIONS = 3

        // 누적 인증 횟수를 목표 횟수로 나눈 정수 백분율이다. 목표보다 많이 인증해도 100을 넘지 않는다.
        fun achievementRate(
            verificationCount: Long,
            targetCount: Long,
        ): Int {
            return (verificationCount * 100.0 / targetCount).coerceAtMost(100.0).roundToInt()
        }

        // 공약 전체 기간에 채워야 하는 목표 인증 횟수다. 월요일부터 일요일까지를 한 주로 보고,
        // 공약에 포함된 날이 주간 목표 일수보다 적은 주는 포함된 날만큼만 목표에 넣는다.
        fun targetVerificationCount(
            startsOn: LocalDate,
            endsOn: LocalDate,
            weeklyTargetDays: Int,
            dailyTargetCount: Int,
        ): Long {
            var weekStart = startsOn
            var targetDays = 0L

            // 첫 주와 마지막 주는 공약에 포함된 날짜 수만큼만 목표에 넣는다.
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

        fun create(
            groupMemberId: String,
            title: String,
            weeklyTargetDays: Int,
            dailyTargetCount: Int,
            startsOn: LocalDate,
            endsOn: LocalDate,
            today: LocalDate,
            verificationMethods: Set<VerificationMethod> = setOf(VerificationMethod.TEXT),
        ): Promise {
            val period = resolveInitialPeriod(weeklyTargetDays, dailyTargetCount, startsOn, endsOn, today)

            // 선택 가능한 방식은 두 enum 값으로 한정하고 빈 선택은 저장하지 않는다.
            if (verificationMethods.isEmpty()) {
                throw CustomException(ErrorCode.INVALID_INPUT)
            }

            return Promise(
                groupMemberId = groupMemberId,
                title = normalizeTitle(title),
                weeklyTargetDays = weeklyTargetDays,
                dailyTargetCount = dailyTargetCount,
                startsOn = period.start,
                endsOn = period.endInclusive,
                verificationMethods = verificationMethods,
            )
        }

        // 입력 규칙과 저장 값이 같도록 앞뒤 공백, 연속 공백과 한글 조합을 정리한다.
        internal fun normalizeTitle(
            title: String,
        ): String {
            // 컨트롤러를 거치지 않고 생성해도 닉네임과 모임 이름의 공통 정책을 지킨다.
            if (!DisplayNamePolicy.isValid(title)) {
                throw CustomException(ErrorCode.INVALID_INPUT)
            }

            return DisplayNamePolicy.normalize(title)
        }

        private fun resolveInitialPeriod(
            weeklyTargetDays: Int,
            dailyTargetCount: Int,
            startsOn: LocalDate,
            endsOn: LocalDate,
            today: LocalDate,
        ): ClosedRange<LocalDate> {
            // 날짜 자체는 변환하지 않고, 요청 시점의 회원 현지 날짜부터 30일 이내인지 확인한다.
            if (startsOn !in today..today.plusDays(MAX_START_ADVANCE_DAYS.toLong())) {
                throw CustomException(ErrorCode.PROMISE_START_DATE_INVALID)
            }

            validateTargetsAndPeriod(weeklyTargetDays, dailyTargetCount, startsOn, endsOn)

            // 첫 주 보정은 생성할 때만 한다. 보정한 뒤 저장한 시작일이 이후 수정의 고정 기준이다.
            val daysUntilNextMonday = DayOfWeek.SUNDAY.value - startsOn.dayOfWeek.value + 1
            if (weeklyTargetDays != MAX_WEEKLY_TARGET_DAYS && daysUntilNextMonday < weeklyTargetDays) {
                return startsOn.plusDays(daysUntilNextMonday.toLong())..endsOn.plusDays(daysUntilNextMonday.toLong())
            }

            return startsOn..endsOn
        }

        private fun validateTargetsAndPeriod(
            weeklyTargetDays: Int,
            dailyTargetCount: Int,
            startsOn: LocalDate,
            endsOn: LocalDate,
        ) {
            // 주간 일수와 하루 횟수 범위를 확인한 뒤, 두 날짜를 포함한 기간을 계산한다.
            if (weeklyTargetDays !in MIN_WEEKLY_TARGET_DAYS..MAX_WEEKLY_TARGET_DAYS || dailyTargetCount !in MIN_DAILY_TARGET_COUNT..MAX_DAILY_TARGET_COUNT) {
                throw CustomException(ErrorCode.PROMISE_TARGET_INVALID)
            }

            val isDailyTarget = weeklyTargetDays == MAX_WEEKLY_TARGET_DAYS
            val minimumDays = if (isDailyTarget) {
                MIN_DAILY_PERIOD_DAYS
            } else {
                MIN_WEEKLY_PERIOD_DAYS
            }
            val periodDays = ChronoUnit.DAYS.between(startsOn, endsOn) + 1

            // 수정도 고정된 최초 시작일부터 세므로 요청할 때마다 84일 상한이 늘어나지 않는다.
            if (periodDays !in minimumDays.toLong()..MAX_PERIOD_DAYS.toLong()) {
                throw CustomException(ErrorCode.PROMISE_PERIOD_INVALID)
            }
        }
    }

    fun revise(
        title: String,
        weeklyTargetDays: Int,
        dailyTargetCount: Int,
        startsOn: LocalDate,
        endsOn: LocalDate,
        today: LocalDate,
        verificationMethods: Set<VerificationMethod> = this.verificationMethods,
    ) {
        // 최초 저장한 시작일은 바꿀 수 없다. 기존 요청 필드는 유지하되 다른 날짜를 보내면 거절한다.
        if (startsOn != this.startsOn) {
            throw CustomException(ErrorCode.PROMISE_START_DATE_IMMUTABLE)
        }

        validateTargetsAndPeriod(
            weeklyTargetDays,
            dailyTargetCount,
            this.startsOn,
            endsOn,
        )

        // 종료일을 바꾸는 경우 오늘보다 앞선 날짜로 소급하지 못한다. 같은 설정의 재전송은 허용한다.
        if (endsOn != this.endsOn && endsOn.isBefore(today)) {
            throw CustomException(ErrorCode.PROMISE_END_DATE_PASSED)
        }

        val normalizedTitle = normalizeTitle(title)

        // 수정 요청도 인증 방식을 하나 이상 선택해야 한다.
        if (verificationMethods.isEmpty()) {
            throw CustomException(ErrorCode.INVALID_INPUT)
        }

        // 앱이 같은 수정을 재전송해도 수정 기회를 다시 소비하지 않는다.
        if (this.title == normalizedTitle &&
            this.weeklyTargetDays == weeklyTargetDays && this.dailyTargetCount == dailyTargetCount &&
            this.endsOn == endsOn && this.verificationMethods == verificationMethods
        ) {
            return
        }

        // 같은 설정 재전송을 먼저 처리한 뒤 실제 변경에만 남은 수정 횟수를 적용한다.
        if (revisionCount >= MAX_REVISIONS) {
            throw CustomException(ErrorCode.PROMISE_REVISION_LIMIT)
        }

        this.title = normalizedTitle
        this.verificationMethods = verificationMethods.toSet()
        this.weeklyTargetDays = weeklyTargetDays
        this.dailyTargetCount = dailyTargetCount
        this.endsOn = endsOn
        revisionCount++
    }
}
