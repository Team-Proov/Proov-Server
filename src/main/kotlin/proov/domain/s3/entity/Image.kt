package proov.domain.s3.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import proov.domain.s3.enums.ImageContentType
import proov.domain.s3.enums.ImageStatus
import proov.domain.s3.enums.ImageTargetType
import proov.domain.s3.policy.ImageUploadPolicy
import proov.global.common.entity.BaseCreatedEntity
import java.time.Duration
import java.time.Instant

// S3에 올린 사진 한 장의 기록이다. 객체 자체는 S3에 있고, 누가 올렸고 어디에 연결됐는지와 정리 대상인지를 여기서 관리한다.
// 정리 작업이 행을 실제로 지우므로 소프트 삭제를 쓰지 않는다.
@Entity
@Table(
    name = "images",
    comment = "업로드한 사진",
    indexes = [
        Index(columnList = "target_type, target_id", options = "WHERE target_id IS NOT NULL"),
        Index(columnList = "issued_at", options = "WHERE target_id IS NULL AND status <> 'DISCARDED'"),
        Index(columnList = "status, id", options = "WHERE status = 'DISCARDED'"),
    ],
)
class Image private constructor(
    uploaderUserId: String?,

    // 가입 사진은 회원 IDX가 생기기 전에 발급한다. 가입 시도와 검증한 소셜 계정을 묶은 해시만 저장한다.
    @Column(length = 64, updatable = false, comment = "가입 사진 소유자 확인용 해시")
    private val signUpOwnerHash: String?,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10, updatable = false, comment = "사진 형식")
    val contentType: ImageContentType,

    @Column(nullable = false, updatable = false, comment = "사진 파일의 바이트 수")
    val sizeBytes: Long,

    // 미첨부 사진의 보존 기한을 재는 기준이다. JPA가 채우는 createdAt이 아닌 요청에 진입한 시각을 저장한다.
    @Column(nullable = false, updatable = false, comment = "사진 ID 발급 일시")
    val issuedAt: Instant,
) : BaseCreatedEntity() {
    // 저장할 때 Hibernate가 ID를 채운다. 이 값이 앱이 주고받는 imageId이며 S3 객체 키에도 들어간다.
    @Id
    @Tsid
    @Column(length = 13, comment = "사진 IDX")
    lateinit var id: String
        protected set

    @Column(length = 13, comment = "업로드한 회원 IDX. 가입 사진은 가입이 완료될 때 채운다.")
    var uploaderUserId: String? = uploaderUserId
        protected set

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10, comment = "사진 상태")
    var status: ImageStatus = ImageStatus.PENDING
        protected set

    @Enumerated(EnumType.STRING)
    @Column(length = 20, comment = "연결한 대상 종류")
    var targetType: ImageTargetType? = null
        protected set

    @Column(length = 13, comment = "연결한 대상 IDX")
    var targetId: String? = null
        protected set

    init {
        require(sizeBytes in 1..ImageUploadPolicy.MAX_SIZE_BYTES) { "사진 크기는 1바이트 이상 ${ImageUploadPolicy.MAX_SIZE_BYTES}바이트 이하여야 합니다." }
    }

    companion object {
        // 대상에 연결하지 않은 사진을 발급 시점부터 보존하는 기간이다. 지나면 연결할 수 없고 정리 대상이 된다.
        val UNATTACHED_RETENTION: Duration = Duration.ofHours(24)

        fun create(
            uploaderUserId: String,
            contentType: ImageContentType,
            sizeBytes: Long,
            issuedAt: Instant,
        ): Image {
            return Image(uploaderUserId, null, contentType, sizeBytes, issuedAt)
        }

        fun reserveForSignUp(
            ownerHash: String,
            contentType: ImageContentType,
            sizeBytes: Long,
            issuedAt: Instant,
        ): Image {
            require(ownerHash.length == 64) { "가입 사진 소유자 해시가 필요합니다." }

            return Image(null, ownerHash, contentType, sizeBytes, issuedAt)
        }
    }

    // 가입 전 사진은 회원 IDX가 생긴 뒤에도 같은 키로 조회하고 삭제한다. 가입 정보와 해시는 키에 노출하지 않는다.
    fun objectKey(): String {
        val directory = if (signUpOwnerHash != null) {
            "signup"
        } else {
            checkNotNull(uploaderUserId)
        }

        return ImageUploadPolicy.objectKey(directory, id, contentType)
    }

    // 일반 업로드나 이미 가입을 마친 사진은 같은 소셜 계정으로도 다시 가져갈 수 없다.
    fun isReservedForSignUp(
        ownerHash: String,
        now: Instant,
    ): Boolean {
        return signUpOwnerHash == ownerHash && uploaderUserId == null && status == ImageStatus.PENDING &&
            targetId == null && issuedAt.plus(UNATTACHED_RETENTION).isAfter(now)
    }

    // 실물 검증을 마친 사진을 잠근 뒤 새 회원에게 귀속한다. 가입이 실패하면 이 변경도 함께 롤백된다.
    fun assignToNewProfile(
        userId: String,
    ) {
        check(signUpOwnerHash != null && uploaderUserId == null && status == ImageStatus.PENDING && targetId == null)
        uploaderUserId = userId
        markUploaded()
        attachTo(ImageTargetType.PROFILE, userId)
    }

    // 요청한 회원이 올렸고 아직 쓸 수 있는 사진인지 판단한다. 정리 작업이 표시하기 전이라도 미첨부 보존 기한이 지났으면 쓸 수 없다.
    fun isUsableBy(
        userId: String,
        now: Instant,
    ): Boolean {
        val isUnattachedExpired = targetId == null && !issuedAt.plus(UNATTACHED_RETENTION).isAfter(now)

        return uploaderUserId == userId && status != ImageStatus.DISCARDED && !isUnattachedExpired
    }

    fun isAttachedTo(
        targetType: ImageTargetType,
        targetId: String,
    ): Boolean {
        return this.targetType == targetType && this.targetId == targetId
    }

    // 같은 확인 요청을 다시 받아도 상태를 되돌리거나 바꾸지 않는다.
    fun markUploaded() {
        if (status == ImageStatus.PENDING) {
            status = ImageStatus.UPLOADED
        }
    }

    // 호출자가 사진 행을 잠그고 업로드 완료와 미연결 상태를 확인한 뒤 호출한다.
    fun attachTo(
        targetType: ImageTargetType,
        targetId: String,
    ) {
        this.targetType = targetType
        this.targetId = targetId
    }

    // 대상과의 연결을 끊고 정리 대상으로 확정한다. 이후에는 다시 연결하거나 조회할 수 없다.
    fun discard() {
        status = ImageStatus.DISCARDED
        targetType = null
        targetId = null
    }
}
