package proov.domain.promise.repository

import com.querydsl.jpa.JPQLQueryFactory
import proov.domain.cheer.entity.QCheer.Companion.cheer
import proov.domain.group.entity.QGroup.Companion.group
import proov.domain.group.entity.QGroupMember.Companion.groupMember
import proov.domain.promise.entity.QPromise.Companion.promise
import proov.domain.verification.entity.QVerification.Companion.verification
import java.time.Instant

class PromiseRepositoryCustomImpl(
    private val queryFactory: JPQLQueryFactory,
) : PromiseRepositoryCustom {
    // 공약 작성자의 참여를 확인하고 해당 모임 ID만 읽는다.
    override fun findGroupIdByOwner(
        promiseId: String,
        userId: String,
    ): String? {
        return queryFactory
            .select(groupMember.groupId)
            .from(promise)
            .join(groupMember).on(groupMember.id.eq(promise.groupMemberId))
            .where(
                promise.id.eq(promiseId),
                groupMember.userId.eq(userId),
            )
            .fetchOne()
    }

    // 인증 수 조회에 필요한 소속 모임 ID만 반환한다. 현재 회원의 참여 여부는 GroupService가 확인한다.
    override fun findGroupId(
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

    // 24시간 미만 삭제에만 인증과 응원을 숨긴다. 두 UPDATE는 파사드 트랜잭션에서 함께 커밋하거나 롤백한다.
    override fun deleteVerificationHistory(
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

    // 공약 잠금을 유지한 상태에서 삭제 시각과 기록 보존 결정을 저장한다. 다른 요청의 기존 버전 갱신도 막는다.
    override fun deleteWithHistoryPolicy(
        promiseId: String,
        deletedAt: Instant,
        historyRetained: Boolean,
    ) {
        val updatedCount = queryFactory.update(promise)
            .set(promise.deletedAt, deletedAt)
            .set(promise.updatedAt, deletedAt)
            .set(promise.verificationHistoryRetained, historyRetained)
            .set(promise.version, promise.version.add(1))
            .where(promise.id.eq(promiseId), promise.deletedAt.isNull)
            .execute()

        check(updatedCount == 1L) { "잠근 공약 한 건의 삭제 상태가 저장되어야 합니다." }
    }
}
