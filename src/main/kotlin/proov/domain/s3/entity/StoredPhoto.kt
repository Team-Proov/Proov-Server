package proov.domain.s3.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import proov.domain.s3.enums.PhotoContentType
import proov.domain.s3.enums.PhotoStatus
import proov.domain.s3.enums.PhotoTargetType
import proov.domain.s3.policy.PhotoUploadPolicy
import proov.global.common.entity.BaseCreatedEntity
import java.time.Duration
import java.time.Instant

// S3에 올린 사진 한 장의 기록이다. 객체 자체는 S3에 있고, 누가 올렸고 어디에 연결됐는지와 정리 대상인지를 여기서 관리한다.
// 정리 작업이 행을 실제로 지우므로 소프트 삭제를 쓰지 않는다.
@Entity
@Table(
    name = "stored_photos",
    comment = "업로드한 사진",
    indexes = [
        Index(columnList = "target_type, target_id", options = "WHERE target_id IS NOT NULL"),
        Index(columnList = "issued_at", options = "WHERE target_id IS NULL AND status <> 'DISCARDED'"),
        Index(columnList = "status, id", options = "WHERE status = 'DISCARDED'"),
    ],
)
class StoredPhoto private constructor(
    @Column(nullable = false, length = 13, updatable = false, comment = "업로드한 회원 IDX")
    val uploaderUserId: String,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10, updatable = false, comment = "사진 형식")
    val contentType: PhotoContentType,

    @Column(nullable = false, updatable = false, comment = "사진 파일의 바이트 수")
    val sizeBytes: Long,

    // 미첨부 사진의 보존 기한을 재는 기준이다. JPA가 채우는 createdAt이 아닌 요청에 진입한 시각을 저장한다.
    @Column(nullable = false, updatable = false, comment = "사진 ID 발급 일시")
    val issuedAt: Instant,
) : BaseCreatedEntity() {
    // 저장할 때 Hibernate가 ID를 채운다. 이 값이 앱이 주고받는 photoId이며 S3 객체 키에도 들어간다.
    @Id
    @Tsid
    @Column(length = 13, comment = "사진 IDX")
    lateinit var id: String
        protected set

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10, comment = "사진 상태")
    var status: PhotoStatus = PhotoStatus.PENDING
        protected set

    @Enumerated(EnumType.STRING)
    @Column(length = 20, comment = "연결한 대상 종류")
    var targetType: PhotoTargetType? = null
        protected set

    @Column(length = 13, comment = "연결한 대상 IDX")
    var targetId: String? = null
        protected set

    companion object {
        // 대상에 연결하지 않은 사진을 발급 시점부터 보존하는 기간이다. 지나면 연결할 수 없고 정리 대상이 된다.
        val UNATTACHED_RETENTION: Duration = Duration.ofHours(24)

        fun create(
            uploaderUserId: String,
            contentType: PhotoContentType,
            sizeBytes: Long,
            issuedAt: Instant,
        ): StoredPhoto {
            require(sizeBytes in 1..PhotoUploadPolicy.MAX_SIZE_BYTES) { "사진 크기는 1바이트 이상 ${PhotoUploadPolicy.MAX_SIZE_BYTES}바이트 이하여야 합니다." }

            return StoredPhoto(uploaderUserId, contentType, sizeBytes, issuedAt)
        }
    }

    fun objectKey(): String {
        return PhotoUploadPolicy.objectKey(uploaderUserId, id, contentType)
    }

    // 요청한 회원이 올렸고 아직 쓸 수 있는 사진인지 판단한다. 정리 작업이 표시하기 전이라도 미첨부 보존 기한이 지났으면 쓸 수 없다.
    fun isUsableBy(
        userId: String,
        now: Instant,
    ): Boolean {
        val isUnattachedExpired = targetId == null && !issuedAt.plus(UNATTACHED_RETENTION).isAfter(now)

        return uploaderUserId == userId && status != PhotoStatus.DISCARDED && !isUnattachedExpired
    }

    fun isAttachedTo(
        targetType: PhotoTargetType,
        targetId: String,
    ): Boolean {
        return this.targetType == targetType && this.targetId == targetId
    }

    // 같은 확인 요청을 다시 받아도 상태를 되돌리거나 바꾸지 않는다.
    fun markUploaded() {
        if (status == PhotoStatus.PENDING) {
            status = PhotoStatus.UPLOADED
        }
    }

    // 호출자가 사진 행을 잠그고 업로드 완료와 미연결 상태를 확인한 뒤 호출한다.
    fun attachTo(
        targetType: PhotoTargetType,
        targetId: String,
    ) {
        this.targetType = targetType
        this.targetId = targetId
    }

    // 대상과의 연결을 끊고 정리 대상으로 확정한다. 이후에는 다시 연결하거나 조회할 수 없다.
    fun discard() {
        status = PhotoStatus.DISCARDED
        targetType = null
        targetId = null
    }
}
