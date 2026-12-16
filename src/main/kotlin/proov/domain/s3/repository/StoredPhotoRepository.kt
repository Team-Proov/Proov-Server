package proov.domain.s3.repository

import jakarta.persistence.LockModeType
import org.springframework.data.domain.Limit
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import proov.domain.s3.entity.StoredPhoto
import proov.domain.s3.enums.PhotoStatus
import proov.domain.s3.enums.PhotoTargetType
import java.time.Instant

interface StoredPhotoRepository : JpaRepository<StoredPhoto, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select photo from StoredPhoto photo where photo.id = :photoId")
    fun findByIdForUpdate(
        photoId: String,
    ): StoredPhoto?

    // 여러 대상의 사진을 한 번에 읽는다. ID가 발급 순서이므로 대상 안에서는 올린 순서로 정렬된다.
    fun findByTargetTypeAndTargetIdInOrderById(
        targetType: PhotoTargetType,
        targetIds: Collection<String>,
    ): List<StoredPhoto>

    fun findByStatusOrderById(
        status: PhotoStatus,
        limit: Limit,
    ): List<StoredPhoto>

    // 보존 기한이 지난 미첨부 사진을 한 구문으로 정리 대상으로 바꾼다. 연결 중인 요청이 잠근 행은 그 요청이 끝난 뒤
    // 조건을 다시 평가하므로, 기한 직전에 연결된 사진은 바뀌지 않는다. 일괄 갱신은 감사 리스너를 거치지 않아 수정 시각도 함께 기록한다.
    @Modifying
    @Query(
        """
            update StoredPhoto photo
            set photo.status = :discardedStatus,
                photo.updatedAt = :discardedAt
            where photo.status <> :discardedStatus
              and photo.targetId is null
              and photo.issuedAt <= :issuedBefore
        """,
    )
    fun discardUnattachedIssuedBefore(
        issuedBefore: Instant,
        discardedAt: Instant,
        discardedStatus: PhotoStatus,
    ): Int
}
