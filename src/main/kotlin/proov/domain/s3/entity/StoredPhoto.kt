package proov.domain.s3.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import proov.domain.s3.enums.PhotoTargetType
import java.time.Instant
import java.util.UUID

@Entity
@Table(
    name = "stored_photos",
    indexes = [
        Index(name = "idx_stored_photos_owner", columnList = "owner_id"),
        Index(name = "idx_stored_photos_target", columnList = "target_type,target_id"),
        Index(name = "idx_stored_photos_cleanup", columnList = "cleanup_after"),
    ],
)
class StoredPhoto protected constructor(
    @Column(nullable = false, updatable = false, length = 13)
    val ownerId: String,
    expiresAt: Instant,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    lateinit var id: UUID
        protected set

    @Column(nullable = false)
    var ready: Boolean = false
        protected set

    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    var targetType: PhotoTargetType? = null
        protected set

    @Column(length = 13)
    var targetId: String? = null
        protected set

    // 첨부된 사진은 null이다. 업로드 대기와 삭제 재시도는 이 시각이 지난 행만 가져간다.
    var cleanupAfter: Instant? = expiresAt
        protected set

    @Column(nullable = false)
    var deleting: Boolean = false
        protected set

    companion object {
        fun reserve(
            ownerId: String,
            expiresAt: Instant,
        ): StoredPhoto {
            return StoredPhoto(ownerId, expiresAt)
        }
    }

    fun markReady() {
        ready = true
    }

    fun attach(
        type: PhotoTargetType,
        target: String,
    ) {
        targetType = type
        targetId = target
        cleanupAfter = null
    }

    fun scheduleDeletion(
        nextAttempt: Instant,
    ) {
        deleting = true
        targetType = null
        targetId = null
        cleanupAfter = nextAttempt
    }
}
