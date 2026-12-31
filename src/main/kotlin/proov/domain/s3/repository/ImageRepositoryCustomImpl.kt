package proov.domain.s3.repository

import com.querydsl.core.types.SubQueryExpression
import com.querydsl.jpa.JPAExpressions
import com.querydsl.jpa.JPQLQueryFactory
import proov.domain.promise.entity.QPromise.Companion.promise
import proov.domain.s3.entity.QImage.Companion.image
import proov.domain.s3.enums.ImageStatus
import proov.domain.s3.enums.ImageTargetType
import proov.domain.verification.entity.QVerification.Companion.verification
import java.time.Instant

// 공약을 삭제하거나 참여가 끝났을 때 해당 인증의 사진만 정리 대상으로 바꾼다.
class ImageRepositoryCustomImpl(
    private val queryFactory: JPQLQueryFactory,
) : ImageRepositoryCustom {
    // 참여 ID로 제한해 같은 회원의 다른 모임과 재입장한 뒤에 남긴 기록을 보호한다.
    override fun discardGroupMemberVerificationImages(
        groupMemberIds: Collection<String>,
        discardedAt: Instant,
    ) {
        val verificationIds = JPAExpressions.select(verification.id)
            .from(verification)
            .join(promise).on(promise.id.eq(verification.promiseId))
            .where(promise.groupMemberId.`in`(groupMemberIds))

        discardVerificationImages(verificationIds, discardedAt)
    }

    // 인증 ID를 서버 메모리에 모두 가져오지 않고 하위 조회로 연결된 사진을 찾는다.
    override fun discardPromiseVerificationImages(
        promiseId: String,
        discardedAt: Instant,
    ) {
        val verificationIds = JPAExpressions.select(verification.id)
            .from(verification)
            .where(verification.promiseId.eq(promiseId))

        discardVerificationImages(verificationIds, discardedAt)
    }

    // 대상 ID가 같아도 프로필과 모임 대표 사진은 그대로 둔다. 실제 S3 객체는 커밋 후 정리 작업에서 지운다.
    private fun discardVerificationImages(
        verificationIds: SubQueryExpression<String>,
        discardedAt: Instant,
    ) {
        queryFactory.update(image)
            .set(image.status, ImageStatus.DISCARDED)
            .setNull(image.targetType)
            .setNull(image.targetId)
            .set(image.updatedAt, discardedAt)
            .where(
                image.targetType.eq(ImageTargetType.VERIFICATION),
                image.targetId.`in`(verificationIds),
            )
            .execute()
    }
}
