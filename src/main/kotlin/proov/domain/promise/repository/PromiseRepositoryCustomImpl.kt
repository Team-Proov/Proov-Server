package proov.domain.promise.repository

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository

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

}
