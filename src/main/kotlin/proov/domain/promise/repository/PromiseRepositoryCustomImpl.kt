package proov.domain.promise.repository

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.verification.entity.Verification
import java.sql.ResultSet
import java.sql.Types
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId

@Repository
class PromiseRepositoryCustomImpl(
    private val jdbcClient: JdbcClient,
) : PromiseRepositoryCustom {
    // 출발과 도착 모임을 탈퇴 처리와 같은 ID 순서로 잠그고, 두 참여가 모두 유효할 때만 도착 참여 ID를 반환한다.
    override fun lockDestinationMembership(
        userId: String,
        sourceMembershipId: String,
        destinationGroupId: String,
    ): String? {
        return jdbcClient.sql(
            """
                with locked_groups as materialized (
                    select r.id
                    from groups r
                    join group_members m on m.group_id = r.id
                    where m.user_id = :userId and m.deleted_at is null
                      and (m.id = :sourceMembershipId or r.id = :destinationGroupId)
                      and r.ended_at is null and r.deleted_at is null
                    order by r.id
                    for share of r
                ), locked_memberships as materialized (
                    select m.id, m.group_id
                    from locked_groups g
                    join group_members m on m.group_id = g.id
                    where m.user_id = :userId and m.deleted_at is null
                    order by m.group_id
                    for share of m
                )
                select destination.id
                from locked_memberships destination
                where destination.group_id = :destinationGroupId
                  and exists (select 1 from locked_memberships where id = :sourceMembershipId)
            """,
        )
            .param("userId", userId)
            .param("sourceMembershipId", sourceMembershipId)
            .param("destinationGroupId", destinationGroupId)
            .query(String::class.java)
            .optional()
            .orElse(null)
    }

    // 공약 상세는 홈과 같은 집계를 ID 한 건으로 호출해 달성 기록을 동일하게 읽는다.
    override fun summarizeActivity(
        promiseId: String,
        zoneId: ZoneId,
        today: LocalDate,
    ): PromiseActivity {
        val activityByPromise = summarizeActivities(
            listOf(promiseId),
            zoneId,
            today,
        )

        return activityByPromise[promiseId] ?: PromiseActivity()
    }

    override fun summarizeActivities(
        promiseIds: Collection<String>,
        zoneId: ZoneId,
        today: LocalDate,
    ): Map<String, PromiseActivity> {
        // 공약이 없는 홈은 인증 내역도 읽을 필요가 없다.
        if (promiseIds.isEmpty()) {
            return emptyMap()
        }

        // 회원 현지 날짜별 인증 횟수와 연속 구간을 PostgreSQL에서 공약별로 함께 구한다.
        // 오늘 또는 어제까지 이어진 구간만 현재 연속 일수에 포함한다.
        return jdbcClient.sql(
            """
                with daily as (
                    select promise_id, cast(verified_at at time zone :zoneId as date) as day, count(*) as amount
                    from verifications
                    where promise_id = any(:promiseIds) and deleted_at is null
                    group by promise_id, day
                ), runs as (
                    select promise_id, day,
                           day - cast(row_number() over (partition by promise_id order by day) as integer) as sequence
                    from daily
                    where day <= :today
                ), streaks as (
                    select promise_id, max(day) as last_day, count(*) as days
                    from runs
                    group by promise_id, sequence
                ), totals as (
                    select promise_id, sum(amount) as total, coalesce(sum(amount) filter (where day = :today), 0) as today_amount,
                           array_agg(cast(day - cast(:monday as date) as integer) order by day)
                               filter (where day between :monday and :today) as week_days,
                           array_agg(amount order by day) filter (where day between :monday and :today) as week_counts
                    from daily
                    group by promise_id
                )
                select t.promise_id, t.total, t.today_amount, t.week_days, t.week_counts, coalesce(s.days, 0) as streak_days
                from totals t left join streaks s
                  on s.promise_id = t.promise_id and s.last_day >= cast(:today as date) - 1
            """,
        )
            // 공약 수와 관계없이 PostgreSQL에 배열 매개변수 하나를 전달한다.
            .param(
                "promiseIds",
                promiseIds.toTypedArray(),
                Types.ARRAY,
            )
            .param(
                "zoneId",
                zoneId.toPostgresTimeZone(),
            )
            .param("today", today)
            .param(
                "monday",
                today.with(DayOfWeek.MONDAY),
            )
            .query { row, _ ->
                row.getString("promise_id") to PromiseActivity(
                    verificationCount = row.getLong("total"),
                    currentStreakDays = row.getInt("streak_days"),
                    todayVerificationCount = row.getLong("today_amount"),
                    verificationCountsThisWeek = readWeekCounts(row),
                )
            }
            .list()
            .toMap()
    }

    // 두 배열은 같은 날짜순이며 각각 최대 일곱 원소다. 과거 전체 인증 내역은 DB에서 집계한다.
    private fun readWeekCounts(
        row: ResultSet,
    ): Map<Int, Long> {
        val days = row.getArray("week_days")?.array as? Array<*> ?: return emptyMap()
        val counts = row.getArray("week_counts").array as Array<*>

        return days.indices.associate { (days[it] as Number).toInt() to (counts[it] as Number).toLong() }
    }
}
