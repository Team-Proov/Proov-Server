package proov.domain.pledge.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.CheckConstraint
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import jakarta.persistence.Version
import org.hibernate.annotations.SQLDelete
import org.hibernate.jdbc.Expectation
import proov.global.common.entity.BaseEntity
import proov.global.common.validation.canonicalTsid
import proov.global.common.validation.normalizedTitle
import java.time.Instant

@Entity
@Table(
    name = "pledges",
    comment = "공약",
    indexes = [Index(columnList = "room_member_id, created_at DESC, id DESC")],
    check = [
        CheckConstraint(constraint = "weekly_target_days between 1 and 7"),
        CheckConstraint(constraint = "daily_target_count > 0"),
        CheckConstraint(constraint = "starts_at < ends_at"),
        CheckConstraint(constraint = "revision_count between 0 and 3"),
    ],
)
@SQLDelete(
    sql = "UPDATE pledges SET deleted_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP, version = version + 1 WHERE id = ? AND version = ?",
    verify = Expectation.RowCount::class,
)
class Pledge protected constructor(
    roomMemberId: String,
    title: String,
    weeklyTargetDays: Int,
    dailyTargetCount: Int,
    startsAt: Instant,
    endsAt: Instant,
) : BaseEntity() {
    @Id
    @Tsid
    @Column(length = 13, columnDefinition = "varchar(13)", comment = "공약 IDX")
    lateinit var id: String
        protected set

    // 참여를 참조하면 회원과 모임을 따로 중복 저장하거나 서로 다른 조합으로 갱신하지 않아도 된다.
    @Column(nullable = false, length = 13, columnDefinition = "varchar(13)", comment = "모임 참여 IDX")
    var roomMemberId: String = roomMemberId
        protected set

    @Column(nullable = false, length = 120, comment = "공약 제목")
    var title: String = title
        protected set

    // 주 7일은 매일과 같으므로 별도 주기 타입을 중복 저장하지 않는다.
    @Column(nullable = false, comment = "주간 목표 일수")
    var weeklyTargetDays: Int = weeklyTargetDays
        protected set

    @Column(nullable = false, comment = "하루 목표 인증 횟수")
    var dailyTargetCount: Int = dailyTargetCount
        protected set

    @Column(nullable = false, comment = "공약 시작 일시")
    var startsAt: Instant = startsAt
        protected set

    /** 종료 경계를 미포함으로 두어 날짜 변경 시각의 인증을 두 기간에 중복 산정하지 않는다. */
    @Column(nullable = false, comment = "공약 종료 일시")
    var endsAt: Instant = endsAt
        protected set

    @Column(nullable = false, comment = "공약 수정 횟수")
    var revisionCount: Int = 0
        protected set

    // 동시 수정이 횟수 제한을 덮어쓰지 않도록 낙관적 잠금을 사용한다.
    @Version
    @Column(nullable = false, comment = "공약 수정 버전")
    var version: Long = 0
        protected set

    fun revise(
        roomMemberId: String,
        title: String,
        weeklyTargetDays: Int,
        dailyTargetCount: Int,
        startsAt: Instant,
        endsAt: Instant,
    ) {
        check(revisionCount < 3) { "공약은 세 번까지 수정할 수 있습니다." }
        val validatedRoomMemberId = canonicalTsid(roomMemberId)
        val validatedTitle = normalizedTitle(title)
        validateSchedule(weeklyTargetDays, dailyTargetCount, startsAt, endsAt)
        this.roomMemberId = validatedRoomMemberId
        this.title = validatedTitle
        this.weeklyTargetDays = weeklyTargetDays
        this.dailyTargetCount = dailyTargetCount
        this.startsAt = startsAt
        this.endsAt = endsAt
        revisionCount++
    }

    companion object {
        fun create(
            roomMemberId: String,
            title: String,
            weeklyTargetDays: Int,
            dailyTargetCount: Int,
            startsAt: Instant,
            endsAt: Instant,
        ): Pledge {
            validateSchedule(weeklyTargetDays, dailyTargetCount, startsAt, endsAt)
            return Pledge(
                roomMemberId = canonicalTsid(roomMemberId),
                title = normalizedTitle(title),
                weeklyTargetDays = weeklyTargetDays,
                dailyTargetCount = dailyTargetCount,
                startsAt = startsAt,
                endsAt = endsAt,
            )
        }

        private fun validateSchedule(
            weeklyTargetDays: Int,
            dailyTargetCount: Int,
            startsAt: Instant,
            endsAt: Instant,
        ) {
            require(weeklyTargetDays in 1..7) { "주간 목표 일수는 1일 이상 7일까지입니다." }
            require(dailyTargetCount > 0) { "하루 목표 인증 횟수는 양수여야 합니다." }
            require(startsAt.isBefore(endsAt)) { "공약 종료 시각은 시작 시각보다 늦어야 합니다." }
        }
    }
}
