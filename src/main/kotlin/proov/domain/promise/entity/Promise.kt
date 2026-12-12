package proov.domain.promise.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.Column
import jakarta.persistence.CollectionTable
import jakarta.persistence.ElementCollection
import jakarta.persistence.JoinColumn
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Index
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
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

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
    @CollectionTable(name = "promise_verification_methods", joinColumns = [JoinColumn(name = "promise_id")])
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

    @Column(nullable = false, comment = "공약 시작일")
    var startsOn: LocalDate = startsOn
        protected set

    @Column(nullable = false, comment = "공약 마지막 인증일")
    var endsOn: LocalDate = endsOn
        protected set

    @Column(nullable = false, comment = "공약 수정 횟수")
    var revisionCount: Int = 0
        protected set

    // 공약 삭제 후에도 나의 인증 기록에서 읽어야 하는 공약인지 구분한다. 일반 공약 조회는 계속 삭제 행을 제외한다.
    // DB 기본값은 새 열을 추가할 때 기존 공약도 미보존 상태로 채우기 위한 값이다.
    @Column(nullable = false, options = "DEFAULT false", comment = "삭제 후 인증 기록 보존 여부")
    val verificationHistoryRetained: Boolean = false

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
        private val VERIFICATION_RETENTION_DELAY = Duration.ofHours(24)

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
            val period = resolvePeriod(weeklyTargetDays, dailyTargetCount, startsOn, endsOn, today)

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

        // 기간과 목표의 유효성을 확인하고, 첫 주 목표를 채울 수 없으면 기간 전체를 다음 월요일로 옮긴다.
        // 날짜 입력은 UTC 시각으로 변환하지 않고 그대로 사용한다. 오늘과 참여 권한은 서비스가 전달한다.
        private fun resolvePeriod(
            weeklyTargetDays: Int,
            dailyTargetCount: Int,
            startsOn: LocalDate,
            endsOn: LocalDate,
            today: LocalDate,
            existingStart: LocalDate? = null,
        ): ClosedRange<LocalDate> {
            // 표시 주기가 매일인지 주간인지와 별개로 목표 일수와 하루 횟수의 저장 범위를 지킨다.
            if (weeklyTargetDays !in MIN_WEEKLY_TARGET_DAYS..MAX_WEEKLY_TARGET_DAYS || dailyTargetCount !in MIN_DAILY_TARGET_COUNT..MAX_DAILY_TARGET_COUNT) {
                throw CustomException(ErrorCode.PROMISE_TARGET_INVALID)
            }

            // 오래 열린 생성 화면의 날짜도 요청 시점의 오늘로 검사한다. 범위를 먼저 검사해 날짜 연산의 넘침도 막는다.
            if (startsOn != existingStart && startsOn !in today..today.plusDays(MAX_START_ADVANCE_DAYS.toLong())) {
                throw CustomException(ErrorCode.PROMISE_START_DATE_INVALID)
            }

            val isDailyTarget = weeklyTargetDays == MAX_WEEKLY_TARGET_DAYS
            val minimumDays = if (isDailyTarget) {
                MIN_DAILY_PERIOD_DAYS
            } else {
                MIN_WEEKLY_PERIOD_DAYS
            }
            val periodDays = ChronoUnit.DAYS.between(startsOn, endsOn) + 1

            // 시작일과 마지막 인증일을 모두 포함해 기간을 센다.
            if (periodDays !in minimumDays.toLong()..MAX_PERIOD_DAYS.toLong()) {
                throw CustomException(ErrorCode.PROMISE_PERIOD_INVALID)
            }

            // 이미 시작한 공약은 기존 시작일을 유지할 수 있다.
            val daysUntilNextMonday = DayOfWeek.SUNDAY.value - startsOn.dayOfWeek.value + 1
            val keepsStartedPeriod = startsOn == existingStart && !startsOn.isAfter(today)
            if (!isDailyTarget && !keepsStartedPeriod && daysUntilNextMonday < weeklyTargetDays) {
                // 첫 주에 목표를 채울 수 없으면 두 날짜를 함께 다음 주로 이동한다.
                return startsOn.plusDays(daysUntilNextMonday.toLong())..endsOn.plusDays(daysUntilNextMonday.toLong())
            }

            return startsOn..endsOn
        }
    }

    // 입력 검증과 날짜 계산을 모두 마친 뒤 상태를 바꿔, 검증 실패 시 일부 값만 수정되지 않게 한다.
    fun revise(
        title: String,
        weeklyTargetDays: Int,
        dailyTargetCount: Int,
        startsOn: LocalDate,
        endsOn: LocalDate,
        today: LocalDate,
        verificationMethods: Set<VerificationMethod> = this.verificationMethods,
    ) {
        // TODO: 수정 시 최초 생성 당시의 기간 상한을 고정할지는 기획 확정 후 반영한다.
        val period = resolvePeriod(weeklyTargetDays, dailyTargetCount, startsOn, endsOn, today, this.startsOn)
        val normalizedTitle = normalizeTitle(title)

        // 수정 요청도 인증 방식을 하나 이상 선택해야 한다.
        if (verificationMethods.isEmpty()) {
            throw CustomException(ErrorCode.INVALID_INPUT)
        }

        // 앱이 같은 수정을 재전송해도 수정 기회를 다시 소비하지 않는다.
        if (this.title == normalizedTitle &&
            this.weeklyTargetDays == weeklyTargetDays && this.dailyTargetCount == dailyTargetCount &&
            this.startsOn == period.start && this.endsOn == period.endInclusive && this.verificationMethods == verificationMethods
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
        this.startsOn = period.start
        this.endsOn = period.endInclusive
        revisionCount++
    }

    // 공약 시작일이나 화면 진입 시각이 아닌 실제 생성 시각부터 24시간을 계산한다. 경계 시각부터 기록을 보존한다.
    fun shouldRetainVerificationHistory(
        deletedAt: Instant,
    ): Boolean {
        return !deletedAt.isBefore(createdAt.plus(VERIFICATION_RETENTION_DELAY))
    }

}
