package proov.domain.s3.service

import org.springframework.beans.factory.annotation.Value
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import proov.domain.s3.dto.response.AttachedPhotoResponse
import proov.domain.s3.enums.PhotoTargetType
import proov.domain.s3.repository.StoredPhotoRepository
import proov.domain.user.event.UserWithdrawn
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import java.time.Clock
import java.time.Duration
import java.util.UUID

@Service
class PhotoAttachmentService(
    private val repository: StoredPhotoRepository,
    private val presigner: S3Presigner,
    private val clock: Clock,

    @param:Value("\${proov.s3.bucket:}") private val bucket: String,
) {
    // 호출자는 인증이나 프로필 소유권을 먼저 확인한다. 대상 저장이 롤백되면 사진 연결도 롤백된다.
    @Transactional(propagation = Propagation.MANDATORY)
    fun attach(
        ownerId: String,
        photoId: UUID,
        targetType: PhotoTargetType,
        targetId: String,
    ) {
        val photo = repository.findOwnedForUpdate(ownerId, photoId)
            ?: throw CustomException(ErrorCode.RESOURCE_NOT_FOUND)
        if (!photo.ready || photo.deleting || photo.cleanupAfter?.let { !clock.instant().isBefore(it) } == true) {
            throw CustomException(ErrorCode.RESOURCE_NOT_FOUND)
        }
        if (photo.targetType != null && (photo.targetType != targetType || photo.targetId != targetId)) {
            throw CustomException(ErrorCode.CONFLICT)
        }
        photo.attach(targetType, targetId)
    }

    // 프로필처럼 사진 한 장만 허용하는 대상은 새 연결이 성공한 뒤 이전 사진만 분리한다.
    @Transactional(propagation = Propagation.MANDATORY)
    fun replaceSingle(
        ownerId: String,
        photoId: UUID,
        targetType: PhotoTargetType,
        targetId: String,
    ) {
        attach(ownerId, photoId, targetType, targetId)
        val now = clock.instant()
        repository.detachOthers(targetType, targetId, photoId, now)
    }

    // 대상 행과 함께 잠근 트랜잭션에서 연결을 없앤다. 외부 파일 정리는 커밋 후 별도 처리한다.
    @Transactional(propagation = Propagation.MANDATORY)
    fun detachAll(
        targetType: PhotoTargetType,
        targetId: String,
    ) {
        val now = clock.instant()
        repository.detachAll(targetType, targetId, now)
    }

    // 탈퇴가 롤백되면 사진 분리도 함께 롤백한다. 아직 전송 중일 수 있는 파일은 기존 정리 기한까지 기다린다.
    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    fun detachOnWithdrawal(
        event: UserWithdrawn,
    ) {
        val now = clock.instant()
        repository.detachOwned(event.userId, now)
    }

    // 대상 접근 권한은 호출한 도메인이 검사한다. UUID만으로 파일을 열 수 있는 공개 API는 제공하지 않는다.
    @Transactional(readOnly = true)
    fun readByTargets(
        targetType: PhotoTargetType,
        targetIds: Collection<String>,
    ): Map<String, List<AttachedPhotoResponse>> {
        if (targetIds.isEmpty()) {
            return emptyMap()
        }
        val photos = repository.findAttachments(targetType, targetIds)

        return photos.groupBy({ requireNotNull(it.targetId) }) { photo ->
            val signed = try {
                presigner.presignGetObject { request ->
                    request.signatureDuration(URL_LIFETIME)
                    request.getObjectRequest { it.bucket(bucket).key(photoObjectKey(photo.ownerId, photo.id)) }
                }
            } catch (exception: SdkException) {
                throw CustomException(
                    ErrorCode.SERVICE_UNAVAILABLE,
                    cause = exception,
                )
            }
            val url = signed.url().toExternalForm()
            AttachedPhotoResponse(photo.id, url)
        }
    }

    companion object {
        private val URL_LIFETIME = Duration.ofMinutes(5)
    }
}

internal fun photoObjectKey(
    ownerId: String,
    photoId: UUID,
): String {
    return "photos/$ownerId/$photoId"
}
