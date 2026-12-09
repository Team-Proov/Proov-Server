package proov.domain.promise.repository

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.verification.entity.Verification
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
            .param(
                "userId",
                userId,
            )
            .param(
                "sourceMembershipId",
                sourceMembershipId,
            )
            .param(
                "destinationGroupId",
                destinationGroupId,
            )
            .query(String::class.java)
            .optional()
            .orElse(null)
    }

    override fun summarizeActivity(
        promiseId: String,
        zoneId: ZoneId,
        today: LocalDate,
    ): PromiseActivity {
        // 회원의 현지 날짜로 묶은 뒤 날짜와 순번의 차이가 같은 행들을 연속 인증 구간으로 계산한다.
        // CTE, 윈도 함수와 AT TIME ZONE을 DB에서 처리해 전체 인증 이력을 메모리로 가져오지 않는다.
        // 수정 전 인증도 전체 횟수에 포함하고, 현재 연속 일수는 오늘 또는 어제까지 이어진 구간만 반환한다.
        return jdbcClient.sql(
            """
                with daily as (
                    select cast(verified_at at time zone :zoneId as date) as day,
                           count(*) as amount
                    from verifications
                    where promise_id = :promiseId and deleted_at is null
                    group by day
                ), runs as (
                    select day,
                           day - cast(row_number() over (order by day) as integer) as sequence
                    from daily
                    where day <= :today
                ), streaks as (
                    select max(day) as last_day, count(*) as days
                    from runs
                    group by sequence
                )
                select coalesce((select sum(amount) from daily), 0) as "verificationCount",
                       coalesce((
                           select days from streaks
                           where last_day >= cast(:today as date) - 1
                           order by last_day desc
                           limit 1
                       ), 0) as "currentStreakDays"
            """,
        )
            .param(
                "promiseId",
                promiseId,
            )
            .param(
                "zoneId",
                zoneId.toPostgresTimeZone(),
            )
            .param(
                "today",
                today,
            )
            .query { row, _ ->
                PromiseActivity(
                    verificationCount = row.getLong("verificationCount"),
                    currentStreakDays = row.getInt("currentStreakDays"),
                )
            }
            .single()
    }
}
