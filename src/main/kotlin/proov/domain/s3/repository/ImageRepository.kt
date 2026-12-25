package proov.domain.s3.repository

import jakarta.persistence.LockModeType
import org.springframework.data.domain.Limit
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import proov.domain.s3.entity.Image
import proov.domain.s3.enums.ImageStatus
import proov.domain.s3.enums.ImageTargetType
import java.time.Instant

interface ImageRepository : JpaRepository<Image, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select image from Image image where image.id = :imageId")
    fun findByIdForUpdate(
        imageId: String,
    ): Image?

    // 여러 대상의 사진을 한 번에 읽는다. ID가 발급 순서이므로 대상 안에서는 올린 순서로 정렬된다.
    fun findByTargetTypeAndTargetIdInOrderById(
        targetType: ImageTargetType,
        targetIds: Collection<String>,
    ): List<Image>

    // 주어진 상태에서 발급 시각이 기준 이하인 사진을 ID 순서로 limit개까지 읽는다. 정리 작업이 업로드 주소가 만료된 사진만 고를 때 쓴다.
    fun findByStatusAndIssuedAtLessThanEqualOrderById(
        status: ImageStatus,
        issuedAt: Instant,
        limit: Limit,
    ): List<Image>

    // 보존 기한이 지난 미첨부 사진을 한 구문으로 정리 대상으로 바꾼다. 연결 중인 요청이 잠근 행은 그 요청이 끝난 뒤
    // 조건을 다시 평가하므로, 기한 직전에 연결된 사진은 바뀌지 않는다. 일괄 갱신은 감사 리스너를 거치지 않아 수정 시각도 함께 기록한다.
    @Modifying
    @Query(
        """
            update Image image
            set image.status = :discardedStatus,
                image.updatedAt = :discardedAt
            where image.status <> :discardedStatus
              and image.targetId is null
              and image.issuedAt <= :issuedBefore
        """,
    )
    fun discardUnattachedIssuedBefore(
        issuedBefore: Instant,
        discardedAt: Instant,
        discardedStatus: ImageStatus,
    ): Int

    // 삭제한 대상들에 연결된 사진을 한 구문으로 분리해 정리 대상으로 바꾼다. 대상이 많아도 사진을 하나씩 읽고 쓰지 않는다.
    // 일괄 갱신은 감사 리스너를 거치지 않아 수정 시각도 함께 기록한다.
    @Modifying
    @Query(
        """
            update Image image
            set image.status = :discardedStatus,
                image.targetType = null,
                image.targetId = null,
                image.updatedAt = :discardedAt
            where image.targetType = :targetType
              and image.targetId in :targetIds
        """,
    )
    fun discardByTargets(
        targetType: ImageTargetType,
        targetIds: Collection<String>,
        discardedAt: Instant,
        discardedStatus: ImageStatus,
    ): Int
}
