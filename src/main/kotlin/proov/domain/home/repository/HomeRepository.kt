package proov.domain.home.repository

import com.querydsl.jpa.JPAExpressions
import com.querydsl.jpa.JPQLQueryFactory
import com.querydsl.jpa.JPQLSubQuery
import org.springframework.stereotype.Repository
import proov.domain.group.entity.QGroup.Companion.group
import proov.domain.group.entity.QGroupMember.Companion.groupMember
import proov.domain.home.dto.projection.HomePromiseProjection
import proov.domain.home.dto.projection.HomeVerificationProjection
import proov.domain.home.dto.projection.QHomePromiseProjection
import proov.domain.home.dto.projection.QHomeVerificationProjection
import proov.domain.promise.entity.QPromise.Companion.promise
import proov.domain.verification.entity.QVerification.Companion.verification
import java.time.LocalDate

// 홈은 자체 엔티티 없이 모임, 공약, 인증을 읽기만 하므로 Spring Data 저장소에 붙이지 않고 조회 전용 빈으로 둔다.
// 나간 참여와 삭제된 모임, 공약, 인증은 각 엔티티의 @SQLRestriction이 모든 조회에서 제외한다.
@Repository
class HomeRepository(
    private val queryFactory: JPQLQueryFactory,
) {
    // 진행 중인 모임에 현재 참여 중인 회원의 공약 가운데 이번 주와 하루라도 겹치는 공약을 누적 인증 수와 함께 읽는다.
    // 최근에 만들거나 참가한 모임의 공약부터, 같은 모임 안에서는 최근에 만든 공약부터 정렬한다.
    fun findWeeklyPromises(
        userId: String,
        weekStartsOn: LocalDate,
        weekEndsOn: LocalDate,
    ): List<HomePromiseProjection> {
        return queryFactory
            .select(
                QHomePromiseProjection(
                    promise,
                    group.id,
                    group.name,
                    verificationCountQuery(),
                ),
            )
            .from(promise)
            .join(groupMember).on(groupMember.id.eq(promise.groupMemberId))
            .join(group).on(group.id.eq(groupMember.groupId))
            .where(
                groupMember.userId.eq(userId),
                group.endedAt.isNull,
                promise.startsOn.loe(weekEndsOn),
                promise.endsOn.goe(weekStartsOn),
            )
            .orderBy(
                groupMember.createdAt.desc(),
                groupMember.id.desc(),
                promise.createdAt.desc(),
                promise.id.desc(),
            )
            .fetch()
    }

    // 인증 당시 저장한 날짜로 이번 주 인증을 읽는다. 현재 시간대로 과거 날짜를 다시 계산하지 않는다.
    fun findWeeklyVerifications(
        promiseIds: Collection<String>,
        weekStartsOn: LocalDate,
        weekEndsOn: LocalDate,
    ): List<HomeVerificationProjection> {
        return queryFactory
            .select(
                QHomeVerificationProjection(
                    verification.promiseId,
                    verification.verificationDate,
                ),
            )
            .from(verification)
            .where(
                verification.promiseId.`in`(promiseIds),
                verification.verificationDate.between(weekStartsOn, weekEndsOn),
            )
            .fetch()
    }

    // 진행 중인 모임에 현재 참여 중인지 확인한다. 온보딩의 모임 단계를 마쳤는지 판단하는 데 쓴다.
    fun existsOngoingGroupMember(
        userId: String,
    ): Boolean {
        return queryFactory.selectOne()
            .from(groupMember)
            .join(group).on(group.id.eq(groupMember.groupId))
            .where(
                groupMember.userId.eq(userId),
                group.endedAt.isNull,
            )
            .fetchFirst() != null
    }

    // 진행 중인 모임에 만든 내 공약이 하나라도 있는지 확인한다. 이번 주에 걸치지 않는 공약도 공약 단계를 마친 것으로 본다.
    fun existsPromiseInOngoingGroup(
        userId: String,
    ): Boolean {
        return queryFactory.selectOne()
            .from(promise)
            .join(groupMember).on(groupMember.id.eq(promise.groupMemberId))
            .join(group).on(group.id.eq(groupMember.groupId))
            .where(
                groupMember.userId.eq(userId),
                group.endedAt.isNull,
            )
            .fetchFirst() != null
    }

    // 공약 행마다 전체 기간에 올린 인증 수를 센다. 달성률은 이번 주가 아닌 누적 인증으로 계산하기 때문이다.
    private fun verificationCountQuery(): JPQLSubQuery<Long> {
        return JPAExpressions
            .select(verification.id.count())
            .from(verification)
            .where(verification.promiseId.eq(promise.id))
    }
}
