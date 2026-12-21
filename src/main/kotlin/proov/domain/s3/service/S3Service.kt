package proov.domain.s3.service

import org.springframework.data.domain.Limit
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import proov.domain.s3.component.PhotoStorage
import proov.domain.s3.dto.command.IssuePhotoUploadUrlCommand
import proov.domain.s3.dto.response.PhotoResponse
import proov.domain.s3.dto.response.PhotoUploadUrlResponse
import proov.domain.s3.entity.Photo
import proov.domain.s3.enums.PhotoContentType
import proov.domain.s3.enums.PhotoStatus
import proov.domain.s3.enums.PhotoTargetType
import proov.domain.s3.policy.PhotoUploadPolicy
import proov.domain.s3.repository.PhotoRepository
import proov.global.config.S3Properties
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock
import java.time.Instant

// 사진 기록의 업로드 예약과 완료 확정, 다른 도메인의 사진 연결과 조회, 정리 작업의 DB 구간을 맡는다.
// 서버가 받아 저장하는 방식과 앱이 직접 올리는 방식이 같은 기록과 객체 키 규칙을 쓴다.
// 연결과 분리는 DB만 확인하며 S3를 호출하지 않는다. 정리 작업의 S3 삭제는 두 트랜잭션 사이에서 스케줄러가 호출한다.
@Service
class S3Service(
    private val photoRepository: PhotoRepository,
    private val photoStorage: PhotoStorage,
    private val properties: S3Properties,
    private val clock: Clock,
) {
    // S3로 보내기 전에 대기 상태의 기록을 먼저 커밋한다. 전송이나 응답이 중간에 끊겨도 정리 작업이 객체를 찾아 지울 수 있다.
    @Transactional
    fun reservePhoto(
        userId: String,
        contentType: PhotoContentType,
        sizeBytes: Long,
        requestedAt: Instant,
    ): Photo {
        return photoRepository.save(
            Photo.create(userId, contentType, sizeBytes, requestedAt),
        )
    }

    @Transactional
    fun issueUploadUrl(
        userId: String,
        command: IssuePhotoUploadUrlCommand,
        requestedAt: Instant,
    ): PhotoUploadUrlResponse {
        // 사진이 아닌 파일과 10MB를 넘는 파일은 앱이 안내 문구를 구분하도록 서로 다른 코드로 거절한다.
        // 두 조건이 겹치면 형식 안내를 우선한다.
        val contentType = PhotoContentType.fromMimeType(command.contentType)
            ?: throw CustomException(ErrorCode.PHOTO_TYPE_NOT_SUPPORTED)
        if (command.contentLength > PhotoUploadPolicy.MAX_SIZE_BYTES) {
            throw CustomException(ErrorCode.PHOTO_SIZE_EXCEEDED)
        }

        // 저장하며 받은 ID가 사진 ID이자 객체 키의 일부다. 서명은 네트워크 호출이 없어 같은 트랜잭션에서 끝낸다.
        // 서명에 실패하면 예약한 기록도 함께 롤백된다.
        val photo = reservePhoto(userId, contentType, command.contentLength, requestedAt)
        val photoKey = photo.objectKey()
        val presignedUpload = photoStorage.presignUpload(photoKey, contentType, command.contentLength, requestedAt)

        return PhotoUploadUrlResponse.of(photo.id, presignedUpload)
    }

    // 잠금 없이 읽어 S3에서 확인할 대상을 얻는다. 없는 사진, 다른 회원의 사진, 정리 대상은 존재를 구분하지 않고 같은 404로 응답한다.
    fun getOwnPhoto(
        userId: String,
        photoId: String,
        requestedAt: Instant,
    ): Photo {
        val photo = photoRepository.findByIdOrNull(photoId)
        if (photo == null || !photo.isUsableBy(userId, requestedAt)) {
            throw CustomException(ErrorCode.PHOTO_NOT_FOUND)
        }

        return photo
    }

    // S3에서 확인한 크기로 업로드 완료를 확정한다. 선언한 크기와 달라 정리 대상으로 표시했으면 false를 반환한다.
    // 그 표시를 커밋해야 하므로 오류는 이 트랜잭션이 끝난 뒤 파사드가 던진다.
    @Transactional
    fun completeUpload(
        userId: String,
        photoId: String,
        uploadedSizeBytes: Long,
        requestedAt: Instant,
    ): Boolean {
        // 사진 한 행을 잠근다. 같은 사진의 중복 확인 요청과 첨부, 정리 표시가 차례를 기다리고 이 트랜잭션이 끝날 때 풀린다.
        // S3를 확인하는 동안 상태가 바뀌었을 수 있어 잠근 뒤 다시 검사한다.
        val photo = photoRepository.findByIdForUpdate(photoId)
        if (photo == null || !photo.isUsableBy(userId, requestedAt)) {
            throw CustomException(ErrorCode.PHOTO_NOT_FOUND)
        }

        // 먼저 도착한 같은 요청이 이미 확정했으면 그대로 성공이다.
        if (photo.status == PhotoStatus.UPLOADED) {
            return true
        }

        // 실제 S3는 서명한 Content-Length와 다른 업로드를 거절한다. 그래도 다른 크기가 저장됐다면 쓸 수 없는 사진으로 정리한다.
        if (uploadedSizeBytes != photo.sizeBytes) {
            photo.discard()

            return false
        }

        photo.markUploaded()

        return true
    }

    // 프로필, 모임, 인증 도메인이 업로드를 마친 사진을 자기 대상에 연결한다. 대상에 대한 권한은 호출한 도메인이 먼저 확인한다.
    // MANDATORY는 호출한 도메인의 트랜잭션에 참여한다. 대상 저장이 롤백되면 사진 연결도 함께 롤백되고,
    // 트랜잭션 없이 호출하면 새로 열지 않고 즉시 실패한다.
    @Transactional(propagation = Propagation.MANDATORY)
    fun attach(
        uploaderUserId: String,
        photoId: String,
        targetType: PhotoTargetType,
        targetId: String,
    ) {
        val attachedAt = clock.instant()

        // 사진 한 행을 잠근다. 같은 사진을 여러 대상에 동시에 연결하는 요청이 차례를 기다리고, 호출한 트랜잭션이 끝날 때 풀린다.
        // 모임과 공약 행을 잠그는 도메인에서는 그 잠금들 다음에 호출한다.
        val photo = photoRepository.findByIdForUpdate(photoId)

        // 없는 사진, 다른 회원이 올린 사진, 정리 대상은 존재를 구분하지 않고 같은 404로 응답한다.
        if (photo == null || !photo.isUsableBy(uploaderUserId, attachedAt)) {
            throw CustomException(ErrorCode.PHOTO_NOT_FOUND)
        }

        // 업로드 주소만 발급받고 완료 확인을 거치지 않은 사진이다.
        if (photo.status == PhotoStatus.PENDING) {
            throw CustomException(ErrorCode.PHOTO_NOT_UPLOADED)
        }

        // 응답을 놓친 앱이 같은 대상에 다시 요청한 경우는 그대로 성공이다.
        if (photo.isAttachedTo(targetType, targetId)) {
            return
        }

        // 한 사진은 한 대상에만 쓴다. 이미 다른 대상에 연결된 사진은 옮기지 않는다.
        if (photo.targetId != null) {
            throw CustomException(ErrorCode.PHOTO_ALREADY_ATTACHED)
        }

        photo.attachTo(targetType, targetId)
    }

    // 프로필 사진이나 모임 대표 이미지처럼 한 장만 갖는 대상에 쓴다. 새 사진을 연결한 뒤 이전 사진을 분리해 정리 대상으로 만든다.
    // 같은 대상의 동시 교체는 호출자가 대상 행(회원, 모임)을 잠가 직렬화한다.
    @Transactional(propagation = Propagation.MANDATORY)
    fun replaceSingle(
        uploaderUserId: String,
        photoId: String,
        targetType: PhotoTargetType,
        targetId: String,
    ) {
        attach(uploaderUserId, photoId, targetType, targetId)

        val targetIds = listOf(targetId)
        photoRepository.findByTargetTypeAndTargetIdInOrderById(targetType, targetIds)
            .filter { it.id != photoId }
            .forEach { it.discard() }
    }

    // 기본 이미지로 되돌리거나 대상을 삭제할 때 연결된 사진을 모두 분리해 정리 대상으로 만든다.
    @Transactional(propagation = Propagation.MANDATORY)
    fun detachAll(
        targetType: PhotoTargetType,
        targetId: String,
    ) {
        val targetIds = listOf(targetId)
        photoRepository.findByTargetTypeAndTargetIdInOrderById(targetType, targetIds)
            .forEach { it.discard() }
    }

    // 여러 대상의 사진을 SELECT 한 번으로 읽어 대상 ID별로 묶는다. 사진이 없는 대상은 결과에 없다.
    // 조회 주소 서명은 S3로 요청을 보내지 않으므로 대상 수가 늘어도 외부 호출이 생기지 않는다.
    fun readByTargets(
        targetType: PhotoTargetType,
        targetIds: Collection<String>,
    ): Map<String, List<PhotoResponse>> {
        if (targetIds.isEmpty()) {
            return emptyMap()
        }

        val photosByTargetId = LinkedHashMap<String, MutableList<PhotoResponse>>()
        for (photo in photoRepository.findByTargetTypeAndTargetIdInOrderById(targetType, targetIds)) {
            val targetId = photo.targetId ?: continue
            val photoKey = photo.objectKey()
            val viewUrl = photoStorage.presignView(photoKey)
            photosByTargetId.getOrPut(targetId) { mutableListOf() }.add(PhotoResponse.of(photo.id, viewUrl))
        }

        return photosByTargetId
    }

    // 보존 기한이 지난 미첨부 사진을 정리 대상으로 확정하고, 지울 사진 한 배치를 읽는다.
    // 정리 대상은 다시 쓸 수 없는 상태라서 이 트랜잭션이 끝난 뒤 잠금 없이 S3 객체를 지워도 연결된 사진을 건드리지 않는다.
    @Transactional
    fun discardExpiredPhotos(
        now: Instant,
    ): List<Photo> {
        val issuedBefore = now.minus(Photo.UNATTACHED_RETENTION)
        photoRepository.discardUnattachedIssuedBefore(issuedBefore, now, PhotoStatus.DISCARDED)
        val batchLimit = Limit.of(properties.cleanupBatchSize)

        return photoRepository.findByStatusOrderById(PhotoStatus.DISCARDED, batchLimit)
    }

    // S3 객체를 지운 사진의 행만 지운다. 다른 서버가 같은 행을 먼저 지웠어도 결과는 같다.
    @Transactional
    fun deletePhotos(
        photoIds: List<String>,
    ) {
        photoRepository.deleteAllByIdInBatch(photoIds)
    }
}
