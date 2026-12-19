package proov.domain.cheer.repository

import com.querydsl.core.types.dsl.CaseBuilder
import com.querydsl.jpa.JPQLQueryFactory
import proov.domain.cheer.dto.projection.QReceivedCheerSummaryProjection
import proov.domain.cheer.dto.projection.ReceivedCheerSummaryProjection
import proov.domain.cheer.entity.QCheer.Companion.cheer
import proov.domain.cheer.enums.CheerType
import proov.domain.group.entity.QGroup.Companion.group
import proov.domain.group.entity.QGroupMember
import proov.domain.promise.entity.QPromise.Companion.promise

class CheerRepositoryCustomImpl(
    private val queryFactory: JPQLQueryFactory,
) : CheerRepositoryCustom {
    // 조회자의 참여 확인과 유형별 집계, 정렬을 SELECT 한 번으로 끝낸다.
    // 응원은 LEFT JOIN이라 받은 응원이 없는 공약도 한 행이 남아, 조회할 수 없는 공약(0행)과 구분된다.
    // 삭제한 응원은 빠진다. 인증을 지우는 곳은 그 인증의 응원도 함께 지우므로 인증 테이블은 읽지 않는다.
    override fun findPromiseReceivedCheers(
        viewerUserId: String,
        promiseId: String,
    ): List<ReceivedCheerSummaryProjection> {
        val promiseOwner = QGroupMember("promiseOwner")
        val viewerMember = QGroupMember("viewerMember")

        // 마지막 수신 시각이 같으면 응원 카드 순서(CheerType 선언 순서)를 따른다. 저장 값이 이름이라 DB 문자열 순서와 다르다.
        val cardOrder = CheerType.entries
            .drop(1)
            .fold(CaseBuilder().`when`(cheer.type.eq(CheerType.entries.first())).then(0)) { cases, cheerType ->
                cases.`when`(cheer.type.eq(cheerType)).then(cheerType.ordinal)
            }
            .otherwise(CheerType.entries.size)

        return queryFactory
            .select(QReceivedCheerSummaryProjection(
                cheer.type,
                cheer.id.count(),
                cheer.sentAt.max(),
            ))
            .from(promise)
            .join(promiseOwner).on(promiseOwner.id.eq(promise.groupMemberId))
            .join(group).on(group.id.eq(promiseOwner.groupId))
            .join(viewerMember).on(
                viewerMember.groupId.eq(group.id),
                viewerMember.userId.eq(viewerUserId),
            )
            .leftJoin(cheer).on(cheer.promiseId.eq(promise.id))
            .where(promise.id.eq(promiseId))
            .groupBy(cheer.type)
            .orderBy(
                cheer.sentAt.max().desc(),
                cardOrder.asc(),
            )
            .fetch()
    }
}
