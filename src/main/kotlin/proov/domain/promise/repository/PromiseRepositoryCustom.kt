package proov.domain.promise.repository

import proov.domain.promise.dto.projection.GroupMemberRecordCountsProjection
import proov.domain.promise.dto.projection.PromiseDailyVerificationCountProjection
import proov.domain.promise.dto.projection.PromiseDeletionPreviewProjection
import proov.domain.promise.dto.projection.PromiseDetailProjection
import java.time.Instant

interface PromiseRepositoryCustom {
    fun findGroupIdByPromiseIdAndViewerId(
        promiseId: String,
        viewerUserId: String,
    ): String?

    fun existsByIdAndViewerId(
        promiseId: String,
        viewerId: String,
    ): Boolean

    fun findGroupIdByPromiseIdAndAuthorId(
        promiseId: String,
        authorId: String,
    ): String?

    fun findGroupIdByPromiseId(
        promiseId: String,
    ): String?

    fun deleteVerificationsAndCheersByPromiseId(
        promiseId: String,
        deletedAt: Instant,
    )

    // 조회자가 공약이 있는 모임에 지금 참여 중이면 공약과 모임, 작성자를, 공약이 없거나 볼 수 없으면 null을 반환한다.
    fun findPromiseDetailByIdAndViewerId(
        promiseId: String,
        viewerUserId: String,
    ): PromiseDetailProjection?

    // 공약에 남긴 인증을 인증할 때 저장한 작성자 날짜별로 센다. 인증이 없는 날은 결과에 없다.
    fun countDailyVerifications(
        promiseId: String,
    ): List<PromiseDailyVerificationCountProjection>

    fun findDeletionPreview(
        promiseId: String,
    ): PromiseDeletionPreviewProjection?

    fun countGroupMemberRecords(
        groupMemberId: String,
        groupId: String,
        userId: String,
    ): GroupMemberRecordCountsProjection
}
