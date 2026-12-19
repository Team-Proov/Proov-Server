package proov.domain.promise.repository

import com.querydsl.jpa.JPQLQueryFactory
import proov.domain.cheer.entity.QCheer.Companion.cheer
import proov.domain.group.entity.QGroup.Companion.group
import proov.domain.group.entity.QGroupMember
import proov.domain.group.entity.QGroupMember.Companion.groupMember
import proov.domain.promise.entity.QPromise.Companion.promise
import proov.domain.verification.entity.QVerification.Companion.verification
import java.time.Instant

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
            .join(viewerMembership).on(
                viewerMembership.groupId.eq(group.id),
                viewerMembership.userId.eq(viewerUserId),
            )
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
            .where(
                verification.promiseId.eq(promiseId),
                verification.deletedAt.isNull,
            )
            .execute()

        queryFactory.update(cheer)
            .set(cheer.deletedAt, deletedAt)
            .set(cheer.updatedAt, deletedAt)
            .where(
                cheer.promiseId.eq(promiseId),
                cheer.deletedAt.isNull,
            )
            .execute()
    }
}
