package proov.domain.s3.repository

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import proov.domain.s3.entity.StoredPhoto
import proov.domain.s3.enums.PhotoTargetType
import java.time.Instant
import java.util.UUID

interface StoredPhotoRepository : JpaRepository<StoredPhoto, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from StoredPhoto p where p.id = :photoId and p.ownerId = :ownerId")
    fun findOwnedForUpdate(
        ownerId: String,
        photoId: UUID,
    ): StoredPhoto?

    @Query("select p from StoredPhoto p where p.targetType = :type and p.targetId in :targetIds order by p.id")
    fun findAttachments(
        type: PhotoTargetType,
        targetIds: Collection<String>,
    ): List<StoredPhoto>

    @Modifying
    @Query("update StoredPhoto p set p.deleting = true, p.cleanupAfter = :now, p.targetType = null, p.targetId = null where p.targetType = :type and p.targetId = :targetId")
    fun detachAll(
        type: PhotoTargetType,
        targetId: String,
        now: Instant,
    ): Int

    @Modifying
    @Query("update StoredPhoto p set p.deleting = true, p.cleanupAfter = :now, p.targetType = null, p.targetId = null where p.targetType = :type and p.targetId = :targetId and p.id <> :keepId")
    fun detachOthers(
        type: PhotoTargetType,
        targetId: String,
        keepId: UUID,
        now: Instant,
    ): Int

    @Modifying
    @Query(
        """
            update StoredPhoto p
            set p.deleting = true,
                p.cleanupAfter = case when p.ready = false then p.cleanupAfter else :now end,
                p.targetType = null, p.targetId = null
            where p.ownerId = :ownerId
        """,
    )
    fun detachOwned(
        ownerId: String,
        now: Instant,
    ): Int

    // 만료 순서로 한 배치만 선점하고, 다른 인스턴스가 처리 중인 행은 기다리지 않는다.
    @Query(
        value = "select * from stored_photos where cleanup_after <= :now order by cleanup_after, id limit 20 for update skip locked",
        nativeQuery = true,
    )
    fun findExpiredForUpdate(
        now: Instant,
    ): List<StoredPhoto>

    @Modifying
    @Query("delete from StoredPhoto p where p.id = :photoId and p.deleting = true")
    fun deleteClaimed(
        photoId: UUID,
    ): Int
}
