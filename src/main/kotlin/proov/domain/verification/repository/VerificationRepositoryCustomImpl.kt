package proov.domain.verification.repository

import com.querydsl.core.group.GroupBy
import com.querydsl.core.types.Predicate
import com.querydsl.jpa.JPAExpressions
import com.querydsl.jpa.JPQLQueryFactory
import proov.domain.cheer.entity.QCheer
import proov.domain.cheer.entity.QCheer.Companion.cheer
import proov.domain.group.entity.QGroup.Companion.group
import proov.domain.group.entity.QGroupMember
import proov.domain.group.entity.QGroupMember.Companion.groupMember
import proov.domain.promise.dto.projection.PromiseDailyVerificationCountProjection
import proov.domain.promise.dto.projection.QPromiseDailyVerificationCountProjection
import proov.domain.promise.entity.QPromise.Companion.promise
import proov.domain.user.entity.QUser.Companion.user
import proov.domain.verification.dto.projection.MyPromiseVerificationSummaryProjection
import proov.domain.verification.dto.projection.QMyPromiseVerificationSummaryProjection
import proov.domain.verification.dto.projection.QVerificationCheerCountProjection
import proov.domain.verification.dto.projection.QVerificationDetailProjection
import proov.domain.verification.dto.projection.QVerificationProjection
import proov.domain.verification.dto.projection.VerificationDetailProjection
import proov.domain.verification.dto.projection.VerificationProjection
import proov.domain.verification.entity.QVerification
import proov.domain.verification.entity.QVerification.Companion.verification
import java.time.LocalDate

class VerificationRepositoryCustomImpl(
    private val queryFactory: JPQLQueryFactory,
) : VerificationRepositoryCustom {
    // 읽을 인증의 ID를 고르는 하위 쿼리 전용 별칭이다. 응원과 조인하는 바깥 조회의 verification과 구별한다.
    private val pickedVerification = QVerification("pickedVerification")

    override fun countDailyVerificationsBetween(
        promiseIds: List<String>,
        startDate: LocalDate,
        endDate: LocalDate,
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
            .where(
                verification.promiseId.`in`(promiseIds),
                verification.authorLocalDate.between(startDate, endDate),
            )
            .groupBy(verification.promiseId, verification.authorLocalDate)
            .fetch()
    }

    override fun countDailyVerifications(
        promiseId: String,
        startDate: LocalDate,
        endDate: LocalDate,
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
            .where(
                verification.promiseId.eq(promiseId),
                verification.authorLocalDate.between(startDate, endDate),
            )
            .groupBy(verification.promiseId, verification.authorLocalDate)
            .fetch()
    }

    override fun findVisibleDetail(
        verificationId: String,
        viewerId: String,
    ): VerificationDetailProjection? {
        // 작성자의 참여(groupMember)와 구별하려고 조회자의 참여에 별칭을 따로 둔다.
        val viewerMembership = QGroupMember("viewerMembership")
        val viewerCheer = QCheer("viewerCheer")

        // 같은 모임의 현재 참여만 허용하며 인증과 받은 응원을 한 SQL로 읽는다.
        return queryFactory.from(verification)
            .join(promise).on(promise.id.eq(verification.promiseId))
            .join(groupMember).on(groupMember.id.eq(promise.groupMemberId))
            .join(group).on(group.id.eq(groupMember.groupId))
            .join(user).on(user.id.eq(groupMember.userId))
            .join(viewerMembership).on(
                viewerMembership.groupId.eq(group.id),
                viewerMembership.userId.eq(viewerId),
            )
            .leftJoin(cheer).on(cheer.verificationId.eq(verification.id))
            // 조회자의 응원은 인증마다 한 건뿐이라 조인해도 유형별 건수가 늘지 않는다.
            .leftJoin(viewerCheer).on(
                viewerCheer.verificationId.eq(verification.id),
                viewerCheer.senderUserId.eq(viewerId),
            )
            .where(verification.id.eq(verificationId))
            .groupBy(verification.id, promise.id, group.id, user.id, viewerCheer.id, cheer.type)
            .transform(
                GroupBy.groupBy(verification.id).list(
                    QVerificationDetailProjection(
                        verification.id,
                        promise.id,
                        promise.title,
                        group.id,
                        group.name,
                        user.id,
                        user.nickname,
                        verification.content,
                        verification.recordedAtUtc,
                        verification.authorLocalDate,
                        viewerCheer.id.isNotNull,
                        GroupBy.list(
                            QVerificationCheerCountProjection(
                                cheer.type,
                                cheer.id.count(),
                            ),
                        ),
                    ),
                ),
            ).firstOrNull()
    }

    // 회원이 현재 참여 중인 모임에 남아 있는 내 공약의 인증 날짜를 중복 없이 읽는다. 종료된 모임의 기록도 포함한다.
    // 삭제된 모임, 참여, 공약, 인증은 각 엔티티의 소프트 삭제 조건으로 빠진다.
    // 인증한 순간 저장한 날짜를 그대로 읽으므로 SQL에서 시간대를 변환하지 않는다.
    override fun findVerificationDatesByUserId(
        userId: String,
    ): List<LocalDate> {
        return queryFactory
            .select(verification.authorLocalDate)
            .distinct()
            .from(verification)
            .join(promise).on(promise.id.eq(verification.promiseId))
            .join(groupMember).on(groupMember.id.eq(promise.groupMemberId))
            .join(group).on(group.id.eq(groupMember.groupId))
            .where(groupMember.userId.eq(userId))
            .fetch()
    }

    // 삭제된 인증, 공약, 참여와 모임은 각 엔티티의 삭제 조건으로 빠진다.
    override fun findPromiseIdByIdAndViewerId(
        verificationId: String,
        viewerUserId: String,
    ): String? {
        val viewerMember = QGroupMember("viewerMember")

        return queryFactory.select(promise.id)
            .from(verification)
            .join(promise).on(promise.id.eq(verification.promiseId))
            .join(groupMember).on(groupMember.id.eq(promise.groupMemberId))
            .join(group).on(group.id.eq(groupMember.groupId))
            .join(viewerMember).on(
                viewerMember.groupId.eq(group.id),
                viewerMember.userId.eq(viewerUserId),
            )
            .where(verification.id.eq(verificationId))
            .fetchOne()
    }

    override fun findPromiseVerifications(
        promiseId: String,
        cursor: String?,
        limit: Int,
    ): List<VerificationProjection> {
        // 응원과 조인하기 전에 인증 ID를 먼저 limit건으로 자른다. 응원 유형이 여러 개여도 페이지가 잘리지 않는다.
        // (promise_id, id) 인덱스를 따라 커서보다 작은 ID부터 필요한 만큼만 읽는다. 첫 페이지는 커서 조건이 없다.
        val pageIds = JPAExpressions.select(pickedVerification.id)
            .from(pickedVerification)
            .where(
                pickedVerification.promiseId.eq(promiseId),
                cursor?.let { pickedVerification.id.lt(it) },
            )
            .orderBy(pickedVerification.id.desc())
            .limit(limit.toLong())

        return fetchVerifications(verification.id.`in`(pageIds))
    }

    override fun findMyPromiseSummaries(
        authorId: String,
        cursor: String?,
        limit: Int,
    ): List<MyPromiseVerificationSummaryProjection> {
        // 공약의 가장 최근 인증 ID다. ID가 만든 시각 순서로 커지므로 이 값의 역순이 최근에 인증한 공약 순서다.
        val latestVerificationId = verification.id.max()

        // 인증과 내부 조인하므로 인증이 없는 공약은 빠진다. 삭제된 공약, 나간 참여, 삭제된 모임과 인증은
        // 각 엔티티의 삭제 조건으로 빠지고, 종료된 모임의 공약은 포함한다.
        return queryFactory.select(
            QMyPromiseVerificationSummaryProjection(
                promise.id,
                promise.title,
                group.id,
                group.name,
                verification.id.count(),
                verification.recordedAtUtc.max(),
                latestVerificationId,
            ),
        )
            .from(promise)
            .join(groupMember).on(groupMember.id.eq(promise.groupMemberId))
            .join(group).on(group.id.eq(groupMember.groupId))
            .join(verification).on(verification.promiseId.eq(promise.id))
            .where(groupMember.userId.eq(authorId))
            .groupBy(promise.id, promise.title, group.id, group.name)
            .having(cursor?.let { latestVerificationId.lt(it) })
            .orderBy(latestVerificationId.desc())
            .limit(limit.toLong())
            .fetch()
    }

    override fun findLatestVerifications(
        promiseIds: List<String>,
        limitPerPromise: Int,
    ): List<VerificationProjection> {
        // 공약마다 최신 인증 ID를 limitPerPromise건 고르는 하위 쿼리를 만들어 OR로 묶는다.
        // 하위 쿼리는 바깥 행을 참조하지 않아 공약마다 한 번만 실행되고, 전체가 SQL 한 번으로 끝난다.
        val isLatestOfItsPromise = promiseIds.map { promiseId ->
            val latestIds = JPAExpressions.select(pickedVerification.id)
                .from(pickedVerification)
                .where(pickedVerification.promiseId.eq(promiseId))
                .orderBy(pickedVerification.id.desc())
                .limit(limitPerPromise.toLong())

            verification.id.`in`(latestIds)
        }.reduce { all, current -> all.or(current) }

        // 하위 쿼리를 OR로만 묶으면 PostgreSQL이 인덱스를 쓰지 못하고 인증 테이블 전체를 읽는다.
        // 바깥 조회를 이 공약들로 먼저 좁혀 (promise_id, id) 인덱스로 해당 공약의 인증만 읽게 한다.
        val belongsToPromises = verification.promiseId.`in`(promiseIds)

        return fetchVerifications(belongsToPromises.and(isLatestOfItsPromise))
    }

    // 조건에 맞는 인증과 유형별 응원 수를 SQL 한 번으로 읽어 인증별로 묶는다. 응원을 따로 조회하지 않는다.
    // 결과는 최근 순(ID 내림차순)이고, 한 인증 안의 응원은 유형 순서다.
    private fun fetchVerifications(
        condition: Predicate,
    ): List<VerificationProjection> {
        return queryFactory.from(verification)
            .leftJoin(cheer).on(cheer.verificationId.eq(verification.id))
            .where(condition)
            .groupBy(
                verification.id,
                verification.promiseId,
                verification.content,
                verification.recordedAtUtc,
                verification.authorLocalDate,
                cheer.type,
            )
            .orderBy(
                verification.id.desc(),
                cheer.type.asc(),
            )
            .transform(
                GroupBy.groupBy(verification.id).list(
                    QVerificationProjection(
                        verification.id,
                        verification.promiseId,
                        verification.content,
                        verification.recordedAtUtc,
                        verification.authorLocalDate,
                        GroupBy.list(
                            QVerificationCheerCountProjection(
                                cheer.type,
                                cheer.id.count(),
                            ),
                        ),
                    ),
                ),
            )
    }
}
