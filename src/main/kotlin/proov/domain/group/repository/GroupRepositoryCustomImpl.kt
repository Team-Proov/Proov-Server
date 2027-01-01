package proov.domain.group.repository

import com.querydsl.core.types.Expression
import com.querydsl.core.types.OrderSpecifier
import com.querydsl.core.types.dsl.BooleanExpression
import com.querydsl.core.types.dsl.CaseBuilder
import com.querydsl.core.types.dsl.Expressions
import com.querydsl.jpa.JPAExpressions
import com.querydsl.jpa.JPQLQuery
import com.querydsl.jpa.JPQLQueryFactory
import proov.domain.cheer.entity.QCheer.Companion.cheer
import proov.domain.group.dto.projection.GroupMemberProfileProjection
import proov.domain.group.dto.projection.GroupPromiseProjection
import proov.domain.group.dto.projection.GroupVerificationRecordProjection
import proov.domain.group.dto.projection.JoinedGroupCountsProjection
import proov.domain.group.dto.projection.JoinedGroupSummaryProjection
import proov.domain.group.dto.projection.QGroupMemberProfileProjection
import proov.domain.group.dto.projection.QGroupPromiseProjection
import proov.domain.group.dto.projection.QGroupVerificationRecordProjection
import proov.domain.group.dto.projection.QJoinedGroupCountsProjection
import proov.domain.group.dto.projection.QJoinedGroupSummaryProjection
import proov.domain.group.entity.Group
import proov.domain.group.entity.QGroup
import proov.domain.group.entity.QGroup.Companion.group
import proov.domain.group.entity.QGroupMember
import proov.domain.group.entity.QGroupMember.Companion.groupMember
import proov.domain.group.enums.GroupMemberRole
import proov.domain.group.enums.GroupStatus
import proov.domain.promise.dto.projection.PromiseDailyVerificationCountProjection
import proov.domain.promise.dto.projection.QPromiseDailyVerificationCountProjection
import proov.domain.promise.entity.QPromise.Companion.promise
import proov.domain.user.entity.QUser
import proov.domain.user.entity.QUser.Companion.user
import proov.domain.verification.entity.QVerification.Companion.verification
import java.time.Instant
import java.time.LocalDate

// 모임 목록과 상세 화면의 조회만 맡는다. 모임이나 공약 수만큼 쿼리가 늘지 않도록 화면에 필요한 묶음 단위로 읽는다.
class GroupRepositoryCustomImpl(
    private val queryFactory: JPQLQueryFactory,
) : GroupRepositoryCustom {
    private val viewerMember = QGroupMember("viewerMember")
    private val cursorMember = QGroupMember("cursorMember")
    private val cursorGroup = QGroup("cursorGroup")
    private val owner = QUser("owner")

    // 진행 중인 모임은 내가 만들거나 참가한 시각, 종료된 모임은 종료 시각이 최근인 것부터 읽는다.
    override fun findJoinedGroupSummaries(
        viewerUserId: String,
        status: GroupStatus,
        cursor: String?,
        limit: Int,
    ): List<JoinedGroupSummaryProjection> {
        val query = when (status) {
            GroupStatus.ONGOING -> joinedGroupSummaryQuery(viewerUserId)
                .where(
                    group.endedAt.isNull,
                    cursor?.let { viewerMember.id.lt(it) },
                )

            GroupStatus.ENDED -> joinedGroupSummaryQuery(viewerUserId)
                .where(
                    group.endedAt.isNotNull,
                    cursor?.let { endedBefore(it) },
                )
                .orderBy(
                    group.endedAt.desc(),
                )
        }

        return query.orderBy(viewerMember.id.desc())
            .limit(limit.toLong())
            .fetch()
    }

    // 회원의 참여는 모임마다 한 건이라 참여를 센 값이 모임 수다. 나간 모임과 삭제된 모임은 엔티티의 삭제 조건으로 빠진다.
    override fun countJoinedGroups(
        userId: String,
    ): JoinedGroupCountsProjection {
        // endedAt이 null인 진행 중 모임은 세지 않으므로 종료된 모임 수가 된다.
        val endedGroupCount = group.endedAt.count()

        return requireNotNull(
            queryFactory.select(
                QJoinedGroupCountsProjection(
                    group.id.count().subtract(endedGroupCount),
                    endedGroupCount,
                ),
            )
                .from(groupMember)
                .join(group).on(group.id.eq(groupMember.groupId))
                .where(groupMember.userId.eq(userId))
                .fetchOne(),
        ) { "그룹 없는 집계는 항상 한 행을 반환합니다." }
    }

    // 참여 확인과 모임 정보를 한 SELECT로 읽는다. 참여하지 않은 모임과 없는 모임은 똑같이 결과가 없다.
    override fun findJoinedGroupSummary(
        viewerUserId: String,
        groupId: String,
    ): JoinedGroupSummaryProjection? {
        return joinedGroupSummaryQuery(viewerUserId)
            .where(group.id.eq(groupId))
            .fetchOne()
    }

    override fun findJoinedGroup(
        viewerUserId: String,
        groupId: String,
    ): Group? {
        // 참여 인원이나 닉네임을 집계하지 않고 현재 참여 여부와 모임만 읽는다.
        return queryFactory.select(group)
            .from(viewerMember)
            .join(group).on(group.id.eq(viewerMember.groupId))
            .where(
                viewerMember.userId.eq(viewerUserId),
                group.id.eq(groupId),
            )
            .fetchOne()
    }

    // 모임장을 맨 앞에 두고 나머지 멤버는 참여한 순서로 읽는다.
    override fun findGroupMemberProfiles(
        groupId: String,
    ): List<GroupMemberProfileProjection> {
        return queryFactory
            .select(
                QGroupMemberProfileProjection(
                    groupMember.id,
                    user.nickname,
                    groupMember.role,
                ),
            )
            .from(groupMember)
            .join(user).on(user.id.eq(groupMember.userId))
            .where(groupMember.groupId.eq(groupId))
            .orderBy(
                ownerFirst(),
                groupMember.id.asc(),
            )
            .fetch()
    }

    // 여러 모임의 공약을 한 번에 읽는다. 참여를 조인해 모임을 나간 회원의 공약은 포함하지 않는다.
    override fun findGroupPromises(
        groupIds: List<String>,
    ): List<GroupPromiseProjection> {
        return groupPromiseQuery()
            // 모임 목록과 상세, 내 공약 탭은 응원 여부를 쓰지 않아 묻지 않는다.
            .select(groupPromiseProjection(Expressions.FALSE))
            .where(groupMember.groupId.`in`(groupIds))
            .fetch()
    }

    // 친구 공약 카드를 응원 버튼 상태까지 한 번에 읽는다.
    // 조회한 회원이 오늘 보낸 직접 응원을 조인해 공약마다 세므로 공약 단위로 묶는다.
    override fun findFriendPromises(
        groupId: String,
        viewerUserId: String,
        cheerDate: LocalDate,
    ): List<GroupPromiseProjection> {
        return groupPromiseQuery()
            .leftJoin(cheer).on(
                cheer.promiseId.eq(promise.id),
                cheer.senderUserId.eq(viewerUserId),
                cheer.promiseCheerDate.eq(cheerDate),
            )
            .select(groupPromiseProjection(cheer.id.count().gt(0L)))
            .where(
                groupMember.groupId.eq(groupId),
                groupMember.userId.ne(viewerUserId),
            )
            .groupBy(promise.id, groupMember.groupId, user.nickname, user.timeZone)
            .fetch()
    }

    override fun findMyPromises(
        groupId: String,
        viewerUserId: String,
    ): List<GroupPromiseProjection> {
        return groupPromiseQuery()
            .select(groupPromiseProjection(Expressions.FALSE))
            .where(
                groupMember.groupId.eq(groupId),
                groupMember.userId.eq(viewerUserId),
            )
            .fetch()
    }

    // (promise_id, author_local_date) 인덱스로 공약별 인증만 읽어 날짜마다 센다. 한 행이 공약 하나의 하루다.
    override fun countDailyVerifications(
        promiseIds: List<String>,
    ): List<PromiseDailyVerificationCountProjection> {
        return queryFactory
            .select(
                QPromiseDailyVerificationCountProjection(
                    verification.promiseId,
                    verification.authorLocalDate,
                    verification.id.count(),
                ),
            )
            .from(verification)
            .where(verification.promiseId.`in`(promiseIds))
            .groupBy(
                verification.promiseId,
                verification.authorLocalDate,
            )
            .fetch()
    }

    override fun findGroupVerifications(
        groupId: String,
        dayStartsAt: Instant,
        nextDayStartsAt: Instant,
        cursor: String?,
        limit: Int,
    ): List<GroupVerificationRecordProjection> {
        // 응원 집계와 달리 인증 한 건이 결과 한 행이므로 페이지 ID를 따로 조회하거나 하위 쿼리로 자를 필요가 없다.
        // 모임 참여, 공약, 인증의 기존 인덱스로 범위를 좁히고 날짜 열에는 함수를 씌우지 않는다.
        return queryFactory.select(
            QGroupVerificationRecordProjection(
                verification.id,
                promise.id,
                promise.title,
                user.nickname,
                verification.content,
                verification.recordedAtUtc,
                verification.authorLocalDate,
            ),
        )
            .from(verification)
            .join(promise).on(promise.id.eq(verification.promiseId))
            .join(groupMember).on(groupMember.id.eq(promise.groupMemberId))
            .join(user).on(user.id.eq(groupMember.userId))
            .where(
                groupMember.groupId.eq(groupId),
                verification.recordedAtUtc.goe(dayStartsAt),
                verification.recordedAtUtc.lt(nextDayStartsAt),
                cursor?.let { verification.id.lt(it) },
            )
            .orderBy(verification.id.desc())
            .limit(limit.toLong())
            .fetch()
    }

    // 커서가 가리키는 모임보다 먼저 종료된 모임을 고른다. 종료 시각이 같으면 목록 순서대로 참여 ID를 비교한다.
    private fun endedBefore(
        cursor: String,
    ): BooleanExpression {
        val cursorEndedAt = JPAExpressions.select(cursorGroup.endedAt)
            .from(cursorMember)
            .join(cursorGroup).on(cursorGroup.id.eq(cursorMember.groupId))
            .where(cursorMember.id.eq(cursor))

        return group.endedAt.lt(cursorEndedAt)
            .or(group.endedAt.eq(cursorEndedAt).and(viewerMember.id.lt(cursor)))
    }

    // 조회한 회원의 현재 참여에서 출발해 모임을 읽고, 같은 모임의 참여 행으로 현재 인원과 모임장 닉네임을 함께 구한다.
    // 모임장 참여가 남아 있지 않아도 내 모임은 보여야 하므로 모임장 회원은 LEFT JOIN으로 읽는다.
    private fun joinedGroupSummaryQuery(
        viewerUserId: String,
    ): JPQLQuery<JoinedGroupSummaryProjection> {
        return queryFactory
            .select(
                QJoinedGroupSummaryProjection(
                    group.id,
                    group.name,
                    group.capacity,
                    group.endedAt,
                    viewerMember.id,
                    viewerMember.role,
                    owner.nickname.max(),
                    groupMember.id.count(),
                ),
            )
            .from(viewerMember)
            .join(group).on(group.id.eq(viewerMember.groupId))
            .join(groupMember).on(groupMember.groupId.eq(group.id))
            .leftJoin(owner).on(
                groupMember.role.eq(GroupMemberRole.OWNER),
                owner.id.eq(groupMember.userId),
            )
            .where(viewerMember.userId.eq(viewerUserId))
            .groupBy(group.id, viewerMember.id)
    }

    // 공약과 작성자를 최신 생성순으로 읽는 공통 부분이다. 달성률에 쓰는 인증은 countDailyVerifications로 따로 읽는다.
    private fun groupPromiseQuery(): JPQLQuery<*> {
        return queryFactory.from(promise)
            .join(groupMember).on(groupMember.id.eq(promise.groupMemberId))
            .join(user).on(user.id.eq(groupMember.userId))
            .orderBy(
                promise.id.desc(),
            )
    }

    private fun groupPromiseProjection(
        cheeredToday: Expression<Boolean>,
    ): QGroupPromiseProjection {
        return QGroupPromiseProjection(
            groupMember.groupId,
            promise.id,
            promise.groupMemberId,
            promise.title,
            promise.weeklyTargetDays,
            promise.dailyTargetCount,
            promise.startsOn,
            promise.endsOn,
            user.nickname,
            user.timeZone,
            cheeredToday,
        )
    }

    private fun ownerFirst(): OrderSpecifier<Int> {
        return CaseBuilder()
            .`when`(groupMember.role.eq(GroupMemberRole.OWNER)).then(0)
            .otherwise(1)
            .asc()
    }
}
