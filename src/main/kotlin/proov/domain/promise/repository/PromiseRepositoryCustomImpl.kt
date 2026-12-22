package proov.domain.promise.repository

import proov.domain.promise.entity.QPromise
import proov.domain.promise.dto.projection.QGroupMemberRecordCountsProjection
import proov.domain.promise.dto.projection.GroupMemberRecordCountsProjection
import com.querydsl.jpa.JPAExpressions
import com.querydsl.core.types.dsl.StringPath
import com.querydsl.core.types.dsl.BooleanExpression
import proov.domain.promise.dto.projection.PromiseDeletionPreviewProjection
import proov.domain.promise.dto.projection.QPromiseDeletionPreviewProjection
import com.querydsl.jpa.JPQLQueryFactory
import proov.domain.promise.dto.projection.PromiseDailyVerificationCountProjection
import proov.domain.promise.dto.projection.PromiseVerificationCountProjection
import proov.domain.promise.dto.projection.QPromiseDailyVerificationCountProjection
import proov.domain.promise.dto.projection.QPromiseVerificationCountProjection
import proov.domain.cheer.entity.QCheer.Companion.cheer
import proov.domain.group.entity.QGroup.Companion.group
import proov.domain.group.entity.QGroupMember
import proov.domain.group.entity.QGroupMember.Companion.groupMember
import proov.domain.promise.entity.QPromise.Companion.promise
import proov.domain.verification.entity.QVerification.Companion.verification
import java.time.Instant
import java.time.LocalDate

class PromiseRepositoryCustomImpl(
    private val queryFactory: JPQLQueryFactory,
) : PromiseRepositoryCustom {
    // 인증이나 응원이 달린 공약을 하위 조회로 확인할 때 쓴다. 바깥 조회가 다루는 공약과 별칭이 겹치지 않게 따로 둔다.
    private val targetPromise = QPromise("targetPromise")

    override fun findUserPromisesWithVerificationCount(
        userId: String,
        periodStartsOn: LocalDate,
        periodEndsOn: LocalDate,
    ): List<PromiseVerificationCountProjection> {
        return queryFactory
            .select(QPromiseVerificationCountProjection(promise, group.id, group.name))
            .from(promise)
            .join(groupMember).on(groupMember.id.eq(promise.groupMemberId))
            .join(group).on(group.id.eq(groupMember.groupId))
            .where(
                groupMember.userId.eq(userId),
                group.endedAt.isNull,
                promise.startsOn.loe(periodEndsOn),
                promise.endsOn.goe(periodStartsOn),
            )
            .orderBy(groupMember.id.desc(), promise.id.desc())
            .fetch()
    }

    // (promise_id, author_local_date) 인덱스로 공약별 인증만 읽어 날짜마다 센다. 한 행이 공약 하나의 하루다.
    override fun findDailyVerificationCounts(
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

    override fun findGroupIdByPromiseIdAndViewerId(
        promiseId: String,
        viewerUserId: String,
    ): String? {
        val viewerMembership = QGroupMember("viewerMembership")

        return queryFactory.select(group.id)
            .from(promise)
            .join(groupMember).on(groupMember.id.eq(promise.groupMemberId))
            .join(group).on(group.id.eq(groupMember.groupId))
            .join(viewerMembership).on(viewerMembership.groupId.eq(group.id), viewerMembership.userId.eq(viewerUserId))
            .where(promise.id.eq(promiseId))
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

    // 기간이 끝난 공약에는 더 인증할 수 없으므로 세지 않는다. 시작일은 보지 않아 아직 시작하지 않은 공약도 만든 공약으로 센다.
    override fun existsInOngoingGroupByAuthorId(
        authorId: String,
        today: LocalDate,
    ): Boolean {
        return queryFactory.selectOne()
            .from(promise)
            .join(groupMember).on(groupMember.id.eq(promise.groupMemberId))
            .join(group).on(group.id.eq(groupMember.groupId))
            .where(
                groupMember.userId.eq(authorId),
                group.endedAt.isNull,
                promise.endsOn.goe(today),
            )
            .fetchFirst() != null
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

    // 주어진 공약 ID가 이 참여가 작성한 공약인지 확인한다. 인증과 받은 응원은 모두 공약 ID로 이어져 같은 조건을 쓴다.
    private fun isWrittenBy(
        promiseId: StringPath,
        groupMemberId: String,
    ): BooleanExpression {
        return JPAExpressions.selectOne()
            .from(targetPromise)
            .where(
                targetPromise.id.eq(promiseId),
                targetPromise.groupMemberId.eq(groupMemberId),
            )
            .exists()
    }

    // 이 회원이 같은 모임의 다른 참여자가 작성한 공약과 그 인증에 보낸 응원이다. 다른 모임에 보낸 응원은 포함하지 않는다.
    private fun isSentToOtherGroupMembers(
        groupMemberId: String,
        groupId: String,
        userId: String,
    ): BooleanExpression {
        val isOtherGroupMemberPromise = JPAExpressions.selectOne()
            .from(targetPromise)
            .join(groupMember).on(groupMember.id.eq(targetPromise.groupMemberId))
            .where(
                targetPromise.id.eq(cheer.promiseId),
                groupMember.groupId.eq(groupId),
                groupMember.id.ne(groupMemberId),
            )
            .exists()

        return cheer.senderUserId.eq(userId).and(isOtherGroupMemberPromise)
    }
}
