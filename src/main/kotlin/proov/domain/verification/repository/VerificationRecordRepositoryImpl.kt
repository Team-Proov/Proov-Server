package proov.domain.verification.repository

import com.querydsl.core.types.Projections
import com.querydsl.core.types.dsl.BooleanExpression
import com.querydsl.core.types.dsl.DateTimeExpression
import com.querydsl.core.types.dsl.StringExpression
import com.querydsl.jpa.JPAExpressions
import com.querydsl.jpa.JPQLQuery
import com.querydsl.jpa.JPQLQueryFactory
import proov.domain.cheer.entity.QCheer.Companion.cheer
import proov.domain.group.entity.QGroup.Companion.group
import proov.domain.group.entity.QGroupMember
import proov.domain.group.entity.QGroupMember.Companion.groupMember
import proov.domain.promise.entity.QPromise.Companion.promise
import proov.domain.user.entity.QUser.Companion.user
import proov.domain.verification.dto.PromiseVerificationSummary
import proov.domain.verification.dto.VerificationCheerCount
import proov.domain.verification.dto.VerificationCursor
import proov.domain.verification.dto.VerificationDetail
import proov.domain.verification.dto.VerificationRecord
import proov.domain.verification.entity.QVerification
import proov.domain.verification.entity.QVerification.Companion.verification
import java.time.Instant

class VerificationRecordRepositoryImpl(
    private val queryFactory: JPQLQueryFactory,
) : VerificationRecordRepository {
    private val latestVerification = QVerification("latestVerification")
    private val viewerMember = QGroupMember("viewerMember")

    // 인증 한 건을 공약, 모임, 작성자와 함께 읽는다. 조회한 회원의 참여가 같은 모임에 있을 때만 결과가 있다.
    override fun findVisibleDetail(
        verificationId: String,
        viewerId: String,
    ): VerificationDetail? {
        return queryFactory
            .select(
                Projections.constructor(
                    VerificationDetail::class.java,
                    verification.id,
                    promise.id,
                    promise.title,
                    group.id,
                    group.name,
                    user.id,
                    user.nickname,
                    verification.content,
                    verification.verifiedAt,
                    verification.verifiedOn,
                ),
            )
            .from(verification)
            .join(promise).on(promise.id.eq(verification.promiseId))
            .join(groupMember).on(groupMember.id.eq(promise.groupMemberId))
            .join(group).on(group.id.eq(groupMember.groupId))
            .join(user).on(user.id.eq(groupMember.userId))
            .join(viewerMember).on(
                viewerMember.groupId.eq(group.id),
                viewerMember.userId.eq(viewerId),
            )
            .where(verification.id.eq(verificationId))
            .fetchOne()
    }

    // 공약 하나의 인증을 최근에 남긴 순서로 읽는다. 커서가 있으면 그 인증 다음부터 읽는다.
    override fun findPromiseRecords(
        promiseId: String,
        cursor: VerificationCursor?,
        limit: Int,
    ): List<VerificationRecord> {
        return recordQuery()
            .where(
                verification.promiseId.eq(promiseId),
                cursor?.let { comesAfter(verification.verifiedAt, verification.id, it) },
            )
            .orderBy(
                verification.verifiedAt.desc(),
                verification.id.desc(),
            )
            .limit(limit.toLong())
            .fetch()
    }

    // 여러 공약의 최신 인증을 한 번에 읽는다. 공약마다 최근 순서로 정해진 건수만 고르는 하위 조회로 공약별 건수를 제한한다.
    override fun findLatestRecordsByPromiseIds(
        promiseIds: Collection<String>,
        limitPerPromise: Int,
    ): List<VerificationRecord> {
        val latestVerificationIds = JPAExpressions
            .select(latestVerification.id)
            .from(latestVerification)
            .where(latestVerification.promiseId.eq(verification.promiseId))
            .orderBy(
                latestVerification.verifiedAt.desc(),
                latestVerification.id.desc(),
            )
            .limit(limitPerPromise.toLong())

        return recordQuery()
            .where(
                verification.promiseId.`in`(promiseIds),
                verification.id.`in`(latestVerificationIds),
            )
            .orderBy(
                verification.verifiedAt.desc(),
                verification.id.desc(),
            )
            .fetch()
    }

    // 여러 인증이 받은 응원을 인증과 유형별로 한 번에 센다. 공약에 직접 보낸 응원은 인증 ID가 없어 포함되지 않는다.
    override fun countCheersByVerificationIds(
        verificationIds: Collection<String>,
    ): List<VerificationCheerCount> {
        return queryFactory
            .select(
                Projections.constructor(
                    VerificationCheerCount::class.java,
                    cheer.verificationId,
                    cheer.type,
                    cheer.id.count(),
                ),
            )
            .from(cheer)
            .where(cheer.verificationId.`in`(verificationIds))
            .groupBy(cheer.verificationId, cheer.type)
            .fetch()
    }

    // 회원이 작성한 공약 가운데 인증이 한 건 이상인 공약을 가장 최근 인증 시각순으로 읽는다.
    // 참여나 모임, 공약, 인증이 삭제되면 조인에서 빠지므로 현재 참여 중인 모임의 기록만 남는다. 종료된 모임과 끝난 공약은 그대로 포함한다.
    override fun findPromiseSummariesByAuthorId(
        authorId: String,
        cursor: VerificationCursor?,
        limit: Int,
    ): List<PromiseVerificationSummary> {
        val latestVerifiedAt = verification.verifiedAt.max()

        return queryFactory
            .select(
                Projections.constructor(
                    PromiseVerificationSummary::class.java,
                    promise.id,
                    promise.title,
                    group.id,
                    group.name,
                    verification.id.count(),
                    latestVerifiedAt,
                ),
            )
            .from(promise)
            .join(groupMember).on(groupMember.id.eq(promise.groupMemberId))
            .join(group).on(group.id.eq(groupMember.groupId))
            .join(verification).on(verification.promiseId.eq(promise.id))
            .where(groupMember.userId.eq(authorId))
            .groupBy(promise.id, promise.title, group.id, group.name)
            .having(cursor?.let { comesAfter(latestVerifiedAt, promise.id, it) })
            .orderBy(
                latestVerifiedAt.desc(),
                promise.id.desc(),
            )
            .limit(limit.toLong())
            .fetch()
    }

    // 인증 날짜는 등록할 때 저장한 값을 읽는다. 조회할 때 작성자 시간대로 다시 계산하지 않는다.
    private fun recordQuery(): JPQLQuery<VerificationRecord> {
        return queryFactory
            .select(
                Projections.constructor(
                    VerificationRecord::class.java,
                    verification.id,
                    verification.promiseId,
                    verification.content,
                    verification.verifiedAt,
                    verification.verifiedOn,
                ),
            )
            .from(verification)
    }

    // 최근 순서에서 커서가 가리키는 항목 다음에 오는 조건이다. 시각이 같으면 ID가 더 작은 항목이 다음이다.
    private fun comesAfter(
        verifiedAt: DateTimeExpression<Instant>,
        id: StringExpression,
        cursor: VerificationCursor,
    ): BooleanExpression {
        return verifiedAt.lt(cursor.verifiedAt)
            .or(verifiedAt.eq(cursor.verifiedAt).and(id.lt(cursor.id)))
    }
}
