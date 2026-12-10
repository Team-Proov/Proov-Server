package proov.domain.user.repository

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import proov.domain.promise.repository.toPostgresTimeZone
import java.sql.Timestamp
import java.time.Instant
import java.time.ZoneId

@Repository
class MyPageRepository(
    private val jdbc: JdbcClient,
) {
    // PostgreSQL에서 회원 현지 날짜를 한 번씩만 남긴다. 날짜에서 순번을 빼면 연속한 날짜들이 같은 구간이 된다.
    // 전체 인증 목록을 앱 서버로 옮기지 않고 현재/최고 일수 한 행만 읽는다.
    fun findVerificationStreak(
        userId: String,
        zone: ZoneId,
        now: Instant,
    ): VerificationStreak {
        val yesterday = now.atZone(zone).toLocalDate().minusDays(1)
        val databaseZone = zone.toPostgresTimeZone()
        val asOf = Timestamp.from(now)

        return jdbc.sql(
            """
                with days as (
                    select distinct cast(v.verified_at at time zone :zone as date) as day
                    from group_members m
                    join groups g on g.id = m.group_id and g.deleted_at is null
                    join promises p on p.group_member_id = m.id and p.deleted_at is null
                    join verifications v on v.promise_id = p.id and v.deleted_at is null
                    where m.user_id = :userId and m.deleted_at is null and v.verified_at <= :now
                ), numbered as (
                    select day, day - cast(row_number() over (order by day) as integer) as run
                    from days
                ), streaks as (
                    select max(day) as last_day, count(*) as duration from numbered group by run
                )
                select coalesce(max(duration) filter (where last_day >= :yesterday), 0) as current,
                       coalesce(max(duration), 0) as longest
                from streaks
            """,
        )
            .param("zone", databaseZone)
            .param("userId", userId)
            .param("now", asOf)
            .param("yesterday", yesterday)
            .query { row, _ ->
                val current = row.getInt("current")
                val longest = row.getInt("longest")
                VerificationStreak(current, longest)
            }
            .single()
    }
}

data class VerificationStreak(
    val current: Int,
    val longest: Int,
)
