package proov.domain.verification.repository

import com.querydsl.core.group.GroupBy
import com.querydsl.core.types.dsl.CaseBuilder
import com.querydsl.core.types.Predicate
import com.querydsl.jpa.JPAExpressions
import com.querydsl.jpa.JPQLQueryFactory
import proov.domain.cheer.entity.QCheer.Companion.cheer
import proov.domain.group.entity.QGroup.Companion.group
import proov.domain.group.entity.QGroupMember
import proov.domain.group.entity.QGroupMember.Companion.groupMember
import proov.domain.promise.entity.QPromise.Companion.promise
import proov.domain.user.entity.QUser.Companion.user
import proov.domain.verification.dto.projection.PromiseVerificationsProjection
import proov.domain.verification.dto.projection.PromiseVerificationSummaryProjection
import proov.domain.verification.dto.projection.QPromiseVerificationSummaryProjection
import proov.domain.verification.dto.projection.QVerificationCheerProjection
import proov.domain.verification.dto.projection.QVerificationCountsProjection
import proov.domain.verification.dto.projection.QVerificationDetailProjection
import proov.domain.verification.dto.projection.QVerificationRecordProjection
import proov.domain.verification.dto.projection.VerificationCountsProjection
import proov.domain.verification.dto.projection.VerificationDetailProjection
import proov.domain.verification.dto.projection.VerificationRecordProjection
import proov.domain.verification.entity.QVerification
import proov.domain.verification.entity.QVerification.Companion.verification
import proov.global.common.pagination.CursorPage
import proov.global.common.pagination.KeysetConditions.afterDescending
import proov.global.common.pagination.TimeCursor
import java.time.LocalDate

class VerificationRecordRepositoryImpl(
    private val queryFactory: JPQLQueryFactory,
) : VerificationRecordRepository {
    // 바깥 인증과 공약별 최신 인증을 구별하는 하위 쿼리 전용 별칭이다.
    private val latestVerification = QVerification("latestVerification")

    override fun findVisibleDetail(
        verificationId: String,
        viewerId: String,
    ): VerificationDetailProjection? {
        val viewerMembership = QGroupMember("viewerMembership")

        // 같은 모임의 현재 참여만 허용하며 인증과 받은 응원을 한 SQL로 읽는다.
        return queryFactory.from(verification)
            .join(promise).on(promise.id.eq(verification.promiseId))
            .join(groupMember).on(groupMember.id.eq(promise.groupMemberId))
            .join(group).on(group.id.eq(groupMember.groupId))
            .join(user).on(user.id.eq(groupMember.userId))
            .join(viewerMembership).on(viewerMembership.groupId.eq(group.id), viewerMembership.userId.eq(viewerId))
            .leftJoin(cheer).on(cheer.verificationId.eq(verification.id))
            .where(verification.id.eq(verificationId))
            .groupBy(verification.id, promise.id, group.id, user.id, cheer.type)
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
                        verification.recordedAt,
                        verification.verificationDate,
                        GroupBy.list(QVerificationCheerProjection(cheer.type, cheer.id.count())),
                    ),
                ),
            ).firstOrNull()
    }

    override fun countForPromise(
        promiseId: String,
        verificationDate: LocalDate,
    ): VerificationCountsProjection {
        val todayCount = CaseBuilder().`when`(verification.verificationDate.eq(verificationDate)).then(1L).otherwise(0L).sumLong().coalesce(0L)

        // 전체 수와 하루 수를 따로 조회하지 않고 한 번에 집계한다.
        return queryFactory.select(QVerificationCountsProjection(verification.id.count(), todayCount))
            .from(verification)
            .where(verification.promiseId.eq(promiseId))
            .fetchOne() ?: VerificationCountsProjection(0, 0)
    }

    override fun findPromiseRecords(
        promiseId: String,
        cursor: TimeCursor?,
        size: Int,
    ): CursorPage<VerificationRecordProjection> {
        // 응원과 조인하기 전에 인증 ID를 한 페이지로 제한한다. 응원 유형이 여러 개여도 페이지가 잘리지 않는다.
        val pageIds = JPAExpressions.select(latestVerification.id)
            .from(latestVerification)
            .where(
                latestVerification.promiseId.eq(promiseId),
                afterDescending(latestVerification.recordedAt, latestVerification.id, cursor),
            )
            .orderBy(
                latestVerification.recordedAt.desc(),
                latestVerification.id.desc(),
            )
            .limit(size + 1L)
        val records = fetchRecords(verification.id.`in`(pageIds))

        return CursorPage.from(records, size) { TimeCursor.of(it.recordedAt, it.verificationId) }
    }

    override fun findMyPromiseRecords(
        authorId: String,
        cursor: TimeCursor?,
        size: Int,
        recordSize: Int,
    ): CursorPage<PromiseVerificationsProjection> {
        val summaries = findMyPromiseSummaries(authorId, cursor, size)
        val summaryPage = CursorPage.from(summaries, size) { TimeCursor.of(it.latestRecordedAt, it.promiseId) }

        // 공약이 없으면 인증 조회도 생략한다.
        if (summaryPage.items.isEmpty()) {
            return CursorPage.empty()
        }

        // 공약마다 ID를 정해진 건수만 읽는 하위 쿼리를 하나의 SQL로 묶는다.
        // 바깥 인증 행을 참조하지 않아 전체 인증마다 동일한 최신 목록을 다시 계산하지 않는다.
        val latestRecordCondition = summaryPage.items.map { summary ->
            val latestRecordIds = JPAExpressions.select(latestVerification.id)
                .from(latestVerification)
                .where(latestVerification.promiseId.eq(summary.promiseId))
                .orderBy(
                    latestVerification.recordedAt.desc(),
                    latestVerification.id.desc(),
                )
                .limit(recordSize + 1L)

            verification.id.`in`(latestRecordIds)
        }.reduce { all, current -> all.or(current) }

        // 하위 쿼리를 OR로만 묶으면 PostgreSQL이 인덱스를 쓰지 못하고 인증 테이블 전체를 읽는다.
        // 바깥 조회를 이 페이지의 공약으로 먼저 좁혀 (promise_id, verified_at, id) 인덱스로 해당 공약의 인증만 읽게 한다.
        val promiseIds = summaryPage.items.map { it.promiseId }
        val recordCondition = verification.promiseId.`in`(promiseIds).and(latestRecordCondition)
        val recordsByPromise = fetchRecords(recordCondition).groupBy { it.promiseId }

        return summaryPage.map { summary ->
            val promiseRecords = recordsByPromise[summary.promiseId].orEmpty()
            val records = CursorPage.from(promiseRecords, recordSize) {
                TimeCursor.of(it.recordedAt, it.verificationId)
            }

            PromiseVerificationsProjection(summary, records)
        }
    }

    private fun findMyPromiseSummaries(
        authorId: String,
        cursor: TimeCursor?,
        size: Int,
    ): List<PromiseVerificationSummaryProjection> {
        val latestRecordedAt = verification.recordedAt.max()

        return queryFactory.select(
            QPromiseVerificationSummaryProjection(
                promise.id,
                promise.title,
                group.id,
                group.name,
                verification.id.count(),
                latestRecordedAt,
            ),
        )
            .from(promise)
            .join(groupMember).on(groupMember.id.eq(promise.groupMemberId))
            .join(group).on(group.id.eq(groupMember.groupId))
            .join(verification).on(verification.promiseId.eq(promise.id))
            .where(groupMember.userId.eq(authorId))
            .groupBy(promise.id, promise.title, group.id, group.name)
            .having(afterDescending(latestRecordedAt, promise.id, cursor))
            .orderBy(
                latestRecordedAt.desc(),
                promise.id.desc(),
            )
            .limit(size + 1L)
            .fetch()
    }

    // 인증과 유형별 응원 수를 한 SQL로 읽고 projection의 인증별 목록으로 묶는다. 별도 응원 조회는 없다.
    private fun fetchRecords(
        recordCondition: Predicate,
    ): List<VerificationRecordProjection> {
        return queryFactory.from(verification)
            .leftJoin(cheer).on(cheer.verificationId.eq(verification.id))
            .where(recordCondition)
            .groupBy(
                verification.id,
                verification.promiseId,
                verification.content,
                verification.recordedAt,
                verification.verificationDate,
                cheer.type,
            )
            .orderBy(
                verification.recordedAt.desc(),
                verification.id.desc(),
                cheer.type.asc(),
            )
            .transform(
                GroupBy.groupBy(verification.id).list(
                    QVerificationRecordProjection(
                        verification.id,
                        verification.promiseId,
                        verification.content,
                        verification.recordedAt,
                        verification.verificationDate,
                        GroupBy.list(
                            QVerificationCheerProjection(
                                cheer.type,
                                cheer.id.count(),
                            ),
                        ),
                    ),
                ),
            )
    }
}
