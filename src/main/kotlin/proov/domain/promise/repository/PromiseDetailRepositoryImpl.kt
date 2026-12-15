package proov.domain.promise.repository

import com.querydsl.jpa.JPQLQueryFactory
import proov.domain.group.entity.QGroup.Companion.group
import proov.domain.group.entity.QGroupMember
import proov.domain.promise.dto.VisiblePromise
import proov.domain.promise.entity.QPromise.Companion.promise
import proov.domain.user.entity.QUser.Companion.user
import proov.domain.verification.entity.QVerification.Companion.verification
import java.time.LocalDate

class PromiseDetailRepositoryImpl(
    private val queryFactory: JPQLQueryFactory,
) : PromiseDetailRepository {
    // 작성자의 참여와 요청자의 참여가 같은 모임에 있는 공약만 읽는다.
    override fun findVisibleDetail(
        promiseId: String,
        viewerId: String,
    ): VisiblePromise? {
        val ownerMembership = QGroupMember("ownerMembership")
        val viewerMembership = QGroupMember("viewerMembership")
        val result = queryFactory.select(promise, group, user)
            .from(promise)
            .join(ownerMembership).on(ownerMembership.id.eq(promise.groupMemberId))
            .join(group).on(group.id.eq(ownerMembership.groupId))
            .join(user).on(user.id.eq(ownerMembership.userId))
            .join(viewerMembership).on(
                viewerMembership.groupId.eq(group.id),
                viewerMembership.userId.eq(viewerId),
            )
            .where(promise.id.eq(promiseId))
            .fetchOne() ?: return null

        return VisiblePromise.from(
            result.get(promise)!!,
            result.get(group)!!,
            result.get(user)!!,
        )
    }

    // 공약에 남긴 인증을 인증할 때 저장한 날짜별로 센다. 날짜를 시간대로 다시 계산하지 않으므로 작성자가 시간대를 옮겨도 결과가 같다.
    override fun countVerificationsByVerifiedOn(
        promiseId: String,
    ): Map<LocalDate, Long> {
        val verificationCount = verification.id.count()

        return queryFactory
            .select(verification.verifiedOn, verificationCount)
            .from(verification)
            .where(verification.promiseId.eq(promiseId))
            .groupBy(verification.verifiedOn)
            .fetch()
            .associate { it.get(verification.verifiedOn)!! to it.get(verificationCount)!! }
    }
}
