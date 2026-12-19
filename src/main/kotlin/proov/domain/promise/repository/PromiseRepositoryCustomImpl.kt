package proov.domain.promise.repository

import com.querydsl.jpa.JPQLQueryFactory
import proov.domain.cheer.entity.QCheer.Companion.cheer
import proov.domain.group.entity.QGroup.Companion.group
import proov.domain.group.entity.QGroupMember
import proov.domain.group.entity.QGroupMember.Companion.groupMember
import proov.domain.promise.dto.projection.PromiseDetailProjection
import proov.domain.promise.dto.projection.QPromiseDetailProjection
import proov.domain.promise.dto.projection.QVerificationDateCountProjection
import proov.domain.promise.entity.QPromise.Companion.promise
import proov.domain.user.entity.QUser.Companion.user
import proov.domain.verification.entity.QVerification.Companion.verification
import java.time.Instant
import java.time.LocalDate

class PromiseRepositoryCustomImpl(
    private val queryFactory: JPQLQueryFactory,
) : PromiseRepositoryCustom {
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
    override fun deleteVerificationsAndCheersByPromiseId(
        promiseId: String,
        deletedAt: Instant,
    ) {
        queryFactory.update(verification)
            .set(verification.deletedAt, deletedAt)
            .set(verification.updatedAt, deletedAt)
            .where(verification.promiseId.eq(promiseId), verification.deletedAt.isNull)
            .execute()

        queryFactory.update(cheer)
            .set(cheer.deletedAt, deletedAt)
            .set(cheer.updatedAt, deletedAt)
            .where(cheer.promiseId.eq(promiseId), cheer.deletedAt.isNull)
            .execute()
    }

    // 작성자의 참여와 요청자의 참여가 같은 모임에 있는 공약만 읽는다.
    override fun findPromiseDetailByIdAndViewerId(
        promiseId: String,
        viewerUserId: String,
    ): PromiseDetailProjection? {
        val ownerMembership = QGroupMember("ownerMembership")
        val viewerMembership = QGroupMember("viewerMembership")

        return queryFactory.select(QPromiseDetailProjection(promise, group.id, group.name, user.id, user.nickname, user.timeZone))
            .from(promise)
            .join(ownerMembership).on(ownerMembership.id.eq(promise.groupMemberId))
            .join(group).on(group.id.eq(ownerMembership.groupId))
            .join(user).on(user.id.eq(ownerMembership.userId))
            .join(viewerMembership).on(
                viewerMembership.groupId.eq(group.id),
                viewerMembership.userId.eq(viewerUserId),
            )
            .where(promise.id.eq(promiseId))
            .fetchOne()
    }

    // 공약에 남긴 인증을 인증할 때 저장한 날짜별로 센다. 날짜를 시간대로 다시 계산하지 않으므로 작성자가 시간대를 옮겨도 결과가 같다.
    override fun findVerificationCountsByDate(
        promiseId: String,
    ): Map<LocalDate, Long> {
        val verificationCount = verification.id.count()

        return queryFactory
            .select(QVerificationDateCountProjection(verification.verificationDate, verificationCount))
            .from(verification)
            .where(verification.promiseId.eq(promiseId))
            .groupBy(verification.verificationDate)
            .fetch()
            .associate { it.verificationDate to it.verificationCount }
    }
}
