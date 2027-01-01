package proov.domain.promise.repository

import proov.domain.promise.entity.QPromise
import proov.domain.promise.dto.projection.QGroupMemberRecordCountsProjection
import proov.domain.promise.dto.projection.GroupMemberRecordCountsProjection
import com.querydsl.jpa.JPAExpressions
import com.querydsl.core.types.Expression
import com.querydsl.core.types.dsl.Expressions
import com.querydsl.core.types.dsl.StringPath
import com.querydsl.core.types.dsl.BooleanExpression
import proov.domain.promise.dto.projection.PromiseAuthorProjection
import proov.domain.promise.dto.projection.QPromiseAuthorProjection
import proov.domain.promise.dto.projection.PromiseDeletionPreviewProjection
import proov.domain.promise.dto.projection.PromiseDetailProjection
import proov.domain.promise.dto.projection.PromiseSummaryProjection
import proov.domain.promise.dto.projection.PromiseWithGroupEndProjection
import proov.domain.promise.dto.projection.TodayPromiseProjection
import proov.domain.promise.dto.projection.QPromiseDeletionPreviewProjection
import proov.domain.promise.dto.projection.QPromiseDetailProjection
import proov.domain.promise.dto.projection.QPromiseSummaryProjection
import proov.domain.promise.dto.projection.QPromiseWithGroupEndProjection
import proov.domain.promise.dto.projection.QTodayPromiseProjection
import com.querydsl.jpa.JPQLQuery
import com.querydsl.jpa.JPQLQueryFactory
import proov.domain.cheer.entity.QCheer.Companion.cheer
import proov.domain.group.entity.QGroup.Companion.group
import proov.domain.group.entity.QGroupMember
import proov.domain.group.entity.QGroupMember.Companion.groupMember
import proov.domain.promise.entity.Promise
import proov.domain.promise.entity.QPromise.Companion.promise
import proov.domain.user.entity.QUser.Companion.user
import proov.domain.verification.entity.QVerification
import proov.domain.verification.entity.QVerification.Companion.verification
import java.time.Instant
import java.time.LocalDate

class PromiseRepositoryCustomImpl(
    private val queryFactory: JPQLQueryFactory,
) : PromiseRepositoryCustom {
    // 인증이나 응원이 달린 공약을 하위 조회로 확인할 때 쓴다. 바깥 조회가 다루는 공약과 별칭이 겹치지 않게 따로 둔다.
    private val targetPromise = QPromise("targetPromise")

    // 인증을 읽는 조회 안에서 같은 날의 인증을 다시 셀 때 쓴다.
    private val dailyVerification = QVerification("dailyVerification")

    override fun countDailyTargetMetPromises(
        userId: String,
        date: LocalDate,
    ): Int {
        // 공약마다 그날의 인증을 세고, 하루 목표 횟수에 도달한 공약만 남긴다.
        return queryFactory.select(promise.id)
            .from(promise)
            .join(groupMember).on(groupMember.id.eq(promise.groupMemberId))
            .join(group).on(group.id.eq(groupMember.groupId))
            .join(verification).on(verification.promiseId.eq(promise.id))
            .where(
                groupMember.userId.eq(userId),
                group.endedAt.isNull,
                promise.startsOn.loe(date),
                promise.endsOn.goe(date),
                verification.authorLocalDate.eq(date),
            )
            .groupBy(promise.id, promise.dailyTargetCount)
            .having(verification.id.count().goe(promise.dailyTargetCount))
            .fetch()
            .size
    }

    override fun findUserPromisesInPeriod(
        userId: String,
        startDate: LocalDate,
        endDate: LocalDate,
    ): List<Promise> {
        return userPromisesInPeriod(userId, startDate, endDate)
            .where(group.endedAt.isNull)
            .fetch()
    }

    override fun findUserPromisesWithGroupEndInPeriod(
        userId: String,
        startDate: LocalDate,
        endDate: LocalDate,
    ): List<PromiseWithGroupEndProjection> {
        return userPromisesInPeriod(userId, startDate, endDate)
            .select(QPromiseWithGroupEndProjection(promise, group.endedAt))
            .fetch()
    }

    override fun findTodayPromises(
        userId: String,
        today: LocalDate,
        mondayOfThisWeek: LocalDate,
        sundayOfThisWeek: LocalDate,
    ): List<TodayPromiseProjection> {
        val isDailyTargetMetToday = promise.dailyTargetCount.loe(verificationCountOn(Expressions.constant(today)))

        // 이번 주에 하루 목표 횟수를 채운 날의 수다. 하루에 몰아서 인증해도 하루로 센다.
        val achievedDayCount = JPAExpressions.select(verification.authorLocalDate.countDistinct())
            .from(verification)
            .where(
                verification.promiseId.eq(promise.id),
                verification.authorLocalDate.between(mondayOfThisWeek, sundayOfThisWeek),
                promise.dailyTargetCount.loe(verificationCountOn(verification.authorLocalDate)),
            )
        val isWeeklyTargetMet = promise.weeklyTargetDays.loe(achievedDayCount)

        return userPromisesInPeriod(userId, today, today)
            .select(
                QTodayPromiseProjection(
                    promise.id,
                    promise.title,
                    group.id,
                    group.name,
                    isDailyTargetMetToday.or(isWeeklyTargetMet),
                ),
            )
            .where(group.endedAt.isNull)
            .orderBy(promise.id.desc())
            .fetch()
    }

    override fun findGroupIdByPromiseIdAndViewerId(
        promiseId: String,
        viewerUserId: String,
    ): String? {
        return viewablePromiseQuery(promiseId, viewerUserId)
            .select(group.id)
            .fetchOne()
    }

    // 조회자가 같은 모임의 현재 참여자일 때만 공약 작성자의 회원 ID와 닉네임을 한 번의 조회로 읽는다.
    override fun findAuthorByPromiseIdAndViewerId(
        promiseId: String,
        viewerId: String,
    ): PromiseAuthorProjection? {
        return viewablePromiseQuery(promiseId, viewerId)
            .join(user).on(user.id.eq(groupMember.userId))
            .select(QPromiseAuthorProjection(user.id, user.nickname))
            .fetchOne()
    }

    // 공약 작성자의 참여에서 모임을 찾고, 조회자가 같은 모임의 현재 참여자인지 한 번의 조회로 확인한다.
    // 삭제된 공약과 나간 참여, 삭제된 모임은 엔티티의 삭제 조건으로 빠진다. 종료된 모임은 읽을 수 있다.
    override fun existsByIdAndViewerId(
        promiseId: String,
        viewerId: String,
    ): Boolean {
        return findGroupIdByPromiseIdAndViewerId(promiseId, viewerId) != null
    }

    // 공약 작성자의 참여를 확인하고 해당 모임 ID만 읽는다.
    override fun findGroupIdByPromiseIdAndAuthorId(
        promiseId: String,
        authorId: String,
    ): String? {
        return queryFactory
            .select(groupMember.groupId)
            .from(promise)
            .join(groupMember).on(groupMember.id.eq(promise.groupMemberId))
            .where(
                promise.id.eq(promiseId),
                groupMember.userId.eq(authorId),
            )
            .fetchOne()
    }

    // 인증 수 조회에 필요한 소속 모임 ID만 반환한다. 현재 회원의 참여 여부는 GroupService가 확인한다.
    override fun findGroupIdByPromiseId(
        promiseId: String,
    ): String? {
        return queryFactory
            .select(group.id)
            .from(promise)
            .join(groupMember).on(groupMember.id.eq(promise.groupMemberId))
            .join(group).on(group.id.eq(groupMember.groupId))
            .where(promise.id.eq(promiseId))
            .fetchOne()
    }

    // 공약에 연결된 인증과 모든 응원을 숨긴다. 공약 삭제와 같은 트랜잭션에서 처리한다.
    // 이미 삭제한 기록은 @SQLRestriction이 일괄 변경에서도 제외해 처음 삭제한 시각이 남는다.
    override fun deleteVerificationsAndCheersByPromiseId(
        promiseId: String,
        deletedAt: Instant,
    ) {
        queryFactory.update(verification)
            .set(verification.deletedAt, deletedAt)
            .set(verification.updatedAt, deletedAt)
            .where(verification.promiseId.eq(promiseId))
            .execute()

        queryFactory.update(cheer)
            .set(cheer.deletedAt, deletedAt)
            .set(cheer.updatedAt, deletedAt)
            .where(cheer.promiseId.eq(promiseId))
            .execute()
    }

    // 참여가 끝난 회원이 이 모임에 남긴 공약과 인증, 받은 응원, 다른 참여자에게 보낸 응원을 숨긴다.
    // 참여 삭제와 같은 트랜잭션에서 처리해 일부만 지워진 상태가 남지 않게 한다.
    override fun deleteGroupMemberRecords(
        groupMemberId: String,
        groupId: String,
        userId: String,
        deletedAt: Instant,
    ) {
        // 인증과 응원은 삭제되지 않은 공약을 거쳐 찾으므로 공약보다 먼저 숨긴다.
        queryFactory.update(verification)
            .set(verification.deletedAt, deletedAt)
            .set(verification.updatedAt, deletedAt)
            .where(
                isWrittenBy(verification.promiseId, groupMemberId),
            )
            .execute()

        // 받은 응원과 보낸 응원을 OR로 묶으면 응원 전체를 읽으므로, 모임 행을 잠근 동안 각자 인덱스를 타는 두 번의 갱신으로 나눈다.
        // 받은 응원은 공약 ID 인덱스로, 보낸 응원은 보낸 회원과 공약 ID 인덱스로 찾는다. 같은 응원은 두 조건에 함께 걸리지 않는다.
        queryFactory.update(cheer)
            .set(cheer.deletedAt, deletedAt)
            .set(cheer.updatedAt, deletedAt)
            .where(
                isWrittenBy(cheer.promiseId, groupMemberId),
            )
            .execute()
        queryFactory.update(cheer)
            .set(cheer.deletedAt, deletedAt)
            .set(cheer.updatedAt, deletedAt)
            .where(
                isSentToOtherGroupMembers(groupMemberId, groupId, userId),
            )
            .execute()

        // 엔티티의 @SQLDelete를 거치지 않는 일괄 변경이라 @Version이 저절로 오르지 않는다. 엔티티 삭제와 같게 버전을 직접 올려,
        // 이 변경 전에 읽은 공약을 뒤늦게 저장하려는 요청이 삭제된 행을 덮어쓰지 못하게 한다.
        // 버전 조건은 걸지 않는다. 공약을 바꾸는 요청은 모두 호출자가 잠근 모임 행을 먼저 기다리므로 이 변경과 겹쳐 실행되지 않는다.
        // 일괄 변경은 영속성 컨텍스트의 엔티티를 고치지 않는다. 같은 트랜잭션에서 이 공약들을 엔티티로 읽어 두었다가 다시 쓰지 않는다.
        queryFactory.update(promise)
            .set(promise.deletedAt, deletedAt)
            .set(promise.updatedAt, deletedAt)
            .set(
                promise.version,
                promise.version.add(1),
            )
            .where(
                promise.groupMemberId.eq(groupMemberId),
            )
            .execute()
    }

    // 공약 삭제가 숨기는 범위와 같은 인증 수와 응원 수를 제목과 함께 한 번의 SELECT로 읽는다.
    override fun findDeletionPreview(
        promiseId: String,
    ): PromiseDeletionPreviewProjection? {
        return queryFactory
            .select(
                QPromiseDeletionPreviewProjection(
                    promise.title,
                    JPAExpressions.select(verification.id.count())
                        .from(verification)
                        .where(verification.promiseId.eq(promise.id)),
                    JPAExpressions.select(cheer.id.count())
                        .from(cheer)
                        .where(cheer.promiseId.eq(promise.id)),
                ),
            )
            .from(promise)
            .where(promise.id.eq(promiseId))
            .fetchOne()
    }

    // 참여 하나가 모임에 남긴 기록 수를 센다. 모임 나가기가 숨기는 범위와 같은 조건으로 세어, 안내한 수와 실제로 사라지는 범위를 맞춘다.
    override fun countGroupMemberRecords(
        groupMemberId: String,
        groupId: String,
        userId: String,
    ): GroupMemberRecordCountsProjection {
        val verificationCount = JPAExpressions.select(verification.id.count())
            .from(verification)
            .where(isWrittenBy(verification.promiseId, groupMemberId))
        val receivedCheerCount = JPAExpressions.select(cheer.id.count())
            .from(cheer)
            .where(isWrittenBy(cheer.promiseId, groupMemberId))
        val sentCheerCount = JPAExpressions.select(cheer.id.count())
            .from(cheer)
            .where(isSentToOtherGroupMembers(groupMemberId, groupId, userId))

        // 네 값을 한 번의 SELECT로 읽어 같은 시점을 가리키게 한다. 집계만 조회하므로 공약이 없어도 0이 담긴 한 행이 나온다.
        return queryFactory
            .select(
                QGroupMemberRecordCountsProjection(
                    promise.id.count(),
                    verificationCount,
                    receivedCheerCount,
                    sentCheerCount,
                ),
            )
            .from(promise)
            .where(promise.groupMemberId.eq(groupMemberId))
            .fetch()
            .single()
    }

    // 작성자의 참여와 요청자의 참여가 같은 모임에 있는 공약만 읽는다.
    override fun findPromiseSummaryByIdAndViewerId(
        promiseId: String,
        viewerUserId: String,
    ): PromiseSummaryProjection? {
        val authorMembership = QGroupMember("authorMembership")
        val viewerMembership = QGroupMember("viewerMembership")

        return queryFactory
            .select(
                QPromiseSummaryProjection(
                    promise,
                    group.id,
                    group.name,
                    group.endedAt,
                    user.id,
                    user.timeZone,
                ),
            )
            .from(promise)
            .join(authorMembership).on(authorMembership.id.eq(promise.groupMemberId))
            .join(group).on(group.id.eq(authorMembership.groupId))
            .join(user).on(user.id.eq(authorMembership.userId))
            .join(viewerMembership).on(
                viewerMembership.groupId.eq(group.id),
                viewerMembership.userId.eq(viewerUserId),
            )
            .where(promise.id.eq(promiseId))
            .fetchOne()
    }

    // 작성자의 참여와 요청자의 참여가 같은 모임에 있는 공약만 읽는다.
    override fun findPromiseDetailByIdAndViewerId(
        promiseId: String,
        viewerUserId: String,
    ): PromiseDetailProjection? {
        val authorMembership = QGroupMember("authorMembership")
        val viewerMembership = QGroupMember("viewerMembership")

        return queryFactory
            .select(
                QPromiseDetailProjection(
                    promise,
                    authorMembership.userId,
                ),
            )
            .from(promise)
            .join(authorMembership).on(authorMembership.id.eq(promise.groupMemberId))
            .join(group).on(group.id.eq(authorMembership.groupId))
            .join(viewerMembership).on(
                viewerMembership.groupId.eq(group.id),
                viewerMembership.userId.eq(viewerUserId),
            )
            .where(promise.id.eq(promiseId))
            .fetchOne()
    }

    // 참여와 진행 기간 조건은 공유하고 모임 종료 여부와 함께 읽을 값은 조회마다 정한다.
    private fun userPromisesInPeriod(
        userId: String,
        startDate: LocalDate,
        endDate: LocalDate,
    ): JPQLQuery<Promise> {
        return queryFactory.selectFrom(promise)
            .join(groupMember).on(groupMember.id.eq(promise.groupMemberId))
            .join(group).on(group.id.eq(groupMember.groupId))
            .where(
                groupMember.userId.eq(userId),
                promise.startsOn.loe(endDate),
                promise.endsOn.goe(startDate),
            )
    }

    // 바깥 조회의 공약이 해당 날짜에 남긴 인증 수다.
    private fun verificationCountOn(
        date: Expression<LocalDate>,
    ): Expression<Long> {
        return JPAExpressions.select(dailyVerification.id.count())
            .from(dailyVerification)
            .where(
                dailyVerification.promiseId.eq(promise.id),
                dailyVerification.authorLocalDate.eq(date),
            )
    }

    // 주어진 공약 ID가 이 참여가 작성한 공약인지 확인한다. 인증과 받은 응원은 모두 공약 ID로 이어져 같은 조건을 쓴다.
    // 작성자의 공약 ID를 참여 인덱스로 먼저 고르고, 바깥 행은 공약 ID 인덱스로 찾도록 IN 하위 조회로 쓴다.
    private fun isWrittenBy(
        promiseId: StringPath,
        groupMemberId: String,
    ): BooleanExpression {
        val writtenPromiseIds = JPAExpressions.select(targetPromise.id)
            .from(targetPromise)
            .where(targetPromise.groupMemberId.eq(groupMemberId))

        return promiseId.`in`(writtenPromiseIds)
    }

    // 이 회원이 같은 모임의 다른 참여자가 작성한 공약과 그 인증에 보낸 응원이다. 다른 모임에 보낸 응원은 포함하지 않는다.
    // 보낸 회원 조건과 다른 참여자의 공약 ID 목록을 함께 걸어 보낸 회원과 공약 ID 인덱스로 찾는다.
    private fun isSentToOtherGroupMembers(
        groupMemberId: String,
        groupId: String,
        userId: String,
    ): BooleanExpression {
        val otherGroupMemberPromiseIds = JPAExpressions.select(targetPromise.id)
            .from(targetPromise)
            .join(groupMember).on(groupMember.id.eq(targetPromise.groupMemberId))
            .where(
                groupMember.groupId.eq(groupId),
                groupMember.id.ne(groupMemberId),
            )

        return cheer.senderUserId.eq(userId).and(cheer.promiseId.`in`(otherGroupMemberPromiseIds))
    }

    // 모임 ID와 작성자 조회에 같은 참여 조건을 쓴다. 모임이 종료돼도 현재 참여자는 인증 내역을 볼 수 있다.
    private fun viewablePromiseQuery(
        promiseId: String,
        viewerUserId: String,
    ): JPQLQuery<*> {
        val viewerMembership = QGroupMember("viewerMembership")

        return queryFactory.from(promise)
            .join(groupMember).on(groupMember.id.eq(promise.groupMemberId))
            .join(group).on(group.id.eq(groupMember.groupId))
            .join(viewerMembership).on(
                viewerMembership.groupId.eq(group.id),
                viewerMembership.userId.eq(viewerUserId),
            )
            .where(promise.id.eq(promiseId))
    }
}
