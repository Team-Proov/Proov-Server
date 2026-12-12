package proov.domain.group.repository

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import proov.domain.group.dto.response.GroupListStatus
import proov.domain.group.dto.response.GroupParticipantResponse
import proov.domain.group.dto.response.GroupPromiseResponse
import proov.domain.group.dto.response.GroupSummaryResponse
import proov.domain.group.dto.response.GroupVerificationResponse
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.group.enums.GroupMemberRole
import proov.domain.promise.entity.Promise
import proov.domain.user.entity.User
import proov.domain.verification.entity.Verification
import java.sql.ResultSet
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

// CTE·LATERAL·윈도 함수로 페이지와 집계를 DB에서 계산하는 전용 JDBC 조회 저장소다.
// JPA 엔티티 갱신 저장소와 분리하며, 사용자 값은 SQL 조각이 아닌 매개변수로 바인딩한다.
@Repository
class GroupReadRepository(
    private val jdbcClient: JdbcClient,
) {
    data class Header(
        val summary: GroupSummaryResponse,
        val viewerMemberId: String,
        val viewerTimeZone: ZoneId?,
    )
    data class MemberRow(
        val userId: String,
        val member: GroupParticipantResponse,
    )

    data class PromiseRow(
        val promise: GroupPromiseResponse,
        val groupAveragePercent: Int,
    )

    fun findPage(
        userId: String,
        status: GroupListStatus,
        offset: Long,
        limit: Int,
    ): List<Header> {
        val (condition, order) = when (status) {
            GroupListStatus.ACTIVE -> "r.ended_at IS NULL" to "joined_at DESC, member_id DESC"
            GroupListStatus.ENDED -> "r.ended_at IS NOT NULL" to "ended_at DESC, group_id DESC"
        }

        return jdbcClient.sql(
            """
            WITH page AS (
                $VISIBLE_GROUPS AND $condition ORDER BY $order LIMIT :limit OFFSET :offset
            )
            $MEMBER_COUNTS ORDER BY $order
            """,
        )
            .param("userId", userId)
            .param("limit", limit)
            .param("offset", offset)
            .query { row, _ -> header(row) }.list()
    }

    fun findGroup(
        userId: String,
        groupId: String,
    ): Header? {
        return jdbcClient.sql("WITH page AS ($VISIBLE_GROUPS AND r.id = :groupId) $MEMBER_COUNTS")
            .param("userId", userId)
            .param("groupId", groupId)
            .query { row, _ -> header(row) }.optional().orElse(null)
    }

    fun averageProgress(
        groupIds: List<String>,
    ): Map<String, Int> {
        return jdbcClient.sql("$PROMISE_PROGRESS SELECT group_id, round(avg(percent)) AS average FROM progress GROUP BY group_id")
            .param("groupIds", groupIds)
            .query { row, _ -> row.getString("group_id") to row.getInt("average") }.list().toMap()
    }

    fun findPromises(
        groupId: String,
    ): List<PromiseRow> {
        return jdbcClient.sql(
            """
                $PROMISE_PROGRESS
                SELECT id, group_member_id, nickname, title, starts_on, ends_on, weekly_target_days, daily_target_count,
                       round(percent) AS percent, round(avg(percent) OVER ()) AS average
                FROM progress
                ORDER BY created_at DESC, id DESC
                """,
        ).param(
            "groupIds",
            listOf(groupId),
        ).query { row, _ ->
            PromiseRow(
                GroupPromiseResponse(
                    promiseId = row.getString("id"),
                    groupMemberId = row.getString("group_member_id"),
                    authorNickname = row.getString("nickname"),
                    title = row.getString("title"),
                    startsOn = row.getObject(
                        "starts_on",
                        LocalDate::class.java,
                    ),
                    endsOn = row.getObject(
                        "ends_on",
                        LocalDate::class.java,
                    ),
                    weeklyTargetDays = row.getInt("weekly_target_days"),
                    dailyTargetCount = row.getInt("daily_target_count"),
                    progressPercent = row.getInt("percent"),
                ),
                groupAveragePercent = row.getInt("average"),
            )
        }.list()
    }

    fun findMembers(
        groupId: String,
    ): List<MemberRow> {
        return jdbcClient.sql(
            """
                SELECT m.id, m.role, m.user_id, u.nickname
                FROM group_members m
                JOIN users u ON u.id = m.user_id AND u.deleted_at IS NULL
                WHERE m.group_id = :groupId AND m.deleted_at IS NULL
                ORDER BY (m.role = 'OWNER') DESC, m.created_at, m.id
                """,
        ).param("groupId", groupId).query { row, _ ->
            MemberRow(
                userId = row.getString("user_id"),
                member = GroupParticipantResponse(
                    groupMemberId = row.getString("id"),
                    nickname = row.getString("nickname"),
                    role = GroupMemberRole.valueOf(row.getString("role")),
                ),
            )
        }.list()
    }

    fun findTodayVerifications(
        groupId: String,
        start: Instant,
        end: Instant,
    ): List<GroupVerificationResponse> {
        return jdbcClient.sql(
            """
                SELECT v.id, v.promise_id, p.title, u.nickname, v.content, v.verified_at
                FROM group_members m
                JOIN users u ON u.id = m.user_id AND u.deleted_at IS NULL
                JOIN promises p ON p.group_member_id = m.id AND p.deleted_at IS NULL
                JOIN verifications v ON v.promise_id = p.id AND v.deleted_at IS NULL
                WHERE m.group_id = :groupId AND m.deleted_at IS NULL
                  AND v.verified_at >= :start AND v.verified_at < :end
                ORDER BY v.verified_at DESC, v.id DESC
                LIMIT 10
                """,
        ).param("groupId", groupId)
            .param(
                "start",
                start.atOffset(ZoneOffset.UTC),
            )
            .param(
                "end",
                end.atOffset(ZoneOffset.UTC),
            )
            .query { row, _ ->
                GroupVerificationResponse(
                    verificationId = row.getString("id"),
                    promiseId = row.getString("promise_id"),
                    promiseTitle = row.getString("title"),
                    authorNickname = row.getString("nickname"),
                    content = row.getString("content"),
                    verifiedAt = row.getTimestamp("verified_at").toInstant(),
                )
            }.list()
    }

    private fun header(
        row: ResultSet,
    ): Header {
        return Header(
            summary = GroupSummaryResponse(
                groupId = row.getString("group_id"),
                name = row.getString("name"),
                ownerNickname = row.getString("owner_nickname"),
                memberCountExcludingOwner = row.getInt("participant_count"),
                capacity = row.getInt("capacity"),
                myRole = GroupMemberRole.valueOf(row.getString("my_role")),
                joinedAt = row.getTimestamp("joined_at").toInstant(),
                endedAt = row.getTimestamp("ended_at")?.toInstant(),
                averageProgressPercent = 0,
            ),
            viewerMemberId = row.getString("member_id"),
            viewerTimeZone = row.getString("time_zone")?.let(ZoneId::of),
        )
    }

    companion object {
        // 회원의 활성 참여에서 출발한다. 방장이 계정을 탈퇴해도 남은 회원은 종료 모임을 볼 수 있다.
        private const val VISIBLE_GROUPS = """
            SELECT r.id AS group_id, r.name, r.capacity, r.ended_at, me.id AS member_id,
                   me.role AS my_role, me.created_at AS joined_at, viewer.time_zone
            FROM group_members me
            JOIN groups r ON r.id = me.group_id AND r.deleted_at IS NULL
            JOIN users viewer ON viewer.id = me.user_id AND viewer.deleted_at IS NULL
            WHERE me.user_id = :userId AND me.deleted_at IS NULL
        """

        // 먼저 페이지를 고른 후 해당 모임의 현 참여자(최대 열 명)만 집계한다.
        private const val MEMBER_COUNTS = """
            SELECT page.*, members.owner_nickname, members.participant_count
            FROM page
            CROSS JOIN LATERAL (
                SELECT max(u.nickname) FILTER (WHERE m.role = 'OWNER') AS owner_nickname,
                       count(*) FILTER (WHERE m.role = 'MEMBER') AS participant_count
                FROM group_members m
                JOIN users u ON u.id = m.user_id AND u.deleted_at IS NULL
                WHERE m.group_id = page.group_id AND m.deleted_at IS NULL
            ) members
        """

        // 주간 목표는 월요일에 시작한다. 첫 주와 마지막 주의 목표 일수는 공약 기간과 겹치는 날까지만 센다.
        private const val PROMISE_PROGRESS = """
            WITH visible_pledges AS (
                SELECT p.id, p.group_member_id, m.group_id, u.nickname, p.title, p.starts_on, p.ends_on,
                       p.created_at, p.weekly_target_days, p.daily_target_count,
                       extract(isodow FROM p.starts_on)::int AS start_weekday,
                       extract(isodow FROM p.ends_on)::int AS end_weekday,
                       p.ends_on - p.starts_on + 1 AS period_days
                FROM group_members m
                JOIN users u ON u.id = m.user_id AND u.deleted_at IS NULL
                JOIN promises p ON p.group_member_id = m.id AND p.deleted_at IS NULL
                WHERE m.group_id IN (:groupIds) AND m.deleted_at IS NULL
            ), verified AS (
                SELECT v.promise_id, count(*) AS total
                FROM visible_pledges p
                JOIN verifications v ON v.promise_id = p.id AND v.deleted_at IS NULL
                GROUP BY v.promise_id
            ), targets AS (
                SELECT p.*,
                       CASE WHEN period_days <= 8 - start_weekday THEN least(weekly_target_days, period_days)
                            ELSE least(weekly_target_days, 8 - start_weekday)
                               + ((period_days - (8 - start_weekday) - end_weekday) / 7) * weekly_target_days
                               + least(weekly_target_days, end_weekday)
                       END AS target_days
                FROM visible_pledges p
            ), progress AS (
                SELECT p.*, least(100.0, 100.0 * coalesce(v.total, 0) / (p.target_days::bigint * p.daily_target_count)) AS percent
                FROM targets p LEFT JOIN verified v ON v.promise_id = p.id
            )
        """
    }
}
