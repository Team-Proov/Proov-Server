package proov.domain.s3.repository

import com.querydsl.jpa.JPAExpressions
import com.querydsl.jpa.JPQLQueryFactory
import proov.domain.s3.entity.QImage.Companion.image
import proov.domain.s3.enums.ImageStatus
import proov.domain.s3.enums.ImageTargetType
import proov.domain.verification.entity.QVerification.Companion.verification
import java.time.Instant

// 삭제하는 공약의 인증 사진만 정리 대상으로 바꾼다.
class ImageRepositoryCustomImpl(
    private val queryFactory: JPQLQueryFactory,
) : ImageRepositoryCustom {
    // 인증 ID를 서버 메모리에 모두 가져오지 않고 하위 조회로 연결된 사진을 찾는다.
    override fun discardPromiseVerificationImages(
        promiseId: String,
        discardedAt: Instant,
    ) {
        val verificationIds = JPAExpressions.select(verification.id)
            .from(verification)
            .where(verification.promiseId.eq(promiseId))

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
