package proov.domain.s3.service

import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.s3.component.PhotoStorage
import proov.domain.s3.dto.command.IssuePhotoUploadUrlCommand
import proov.domain.s3.dto.response.PhotoUploadUrlResponse
import proov.domain.s3.entity.StoredPhoto
import proov.domain.s3.enums.PhotoContentType
import proov.domain.s3.enums.PhotoStatus
import proov.domain.s3.policy.PhotoUploadPolicy
import proov.domain.s3.repository.StoredPhotoRepository
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Instant

// 사진 기록을 예약하고 업로드 완료를 확정한다. 서버가 받아 저장하는 방식과 앱이 직접 올리는 방식이 같은 기록과 객체 키 규칙을 쓴다.
@Service
class PhotoUploadService(
    private val storedPhotoRepository: StoredPhotoRepository,
    private val photoStorage: PhotoStorage,
) {
    // S3로 보내기 전에 대기 상태의 기록을 먼저 커밋한다. 전송이나 응답이 중간에 끊겨도 정리 작업이 객체를 찾아 지울 수 있다.
    @Transactional
    fun reservePhoto(
        userId: String,
        contentType: PhotoContentType,
        sizeBytes: Long,
        requestedAt: Instant,
    ): StoredPhoto {
        return storedPhotoRepository.save(
            StoredPhoto.create(userId, contentType, sizeBytes, requestedAt),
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
        val storedPhoto = reservePhoto(userId, contentType, command.contentLength, requestedAt)
        val photoKey = storedPhoto.objectKey()
        val presignedUpload = photoStorage.presignUpload(photoKey, contentType, command.contentLength, requestedAt)

        return PhotoUploadUrlResponse.of(storedPhoto.id, presignedUpload)
    }

    // 잠금 없이 읽어 S3에서 확인할 대상을 얻는다. 없는 사진, 다른 회원의 사진, 정리 대상은 존재를 구분하지 않고 같은 404로 응답한다.
    fun getOwnPhoto(
        userId: String,
        photoId: String,
        requestedAt: Instant,
    ): StoredPhoto {
        val storedPhoto = storedPhotoRepository.findByIdOrNull(photoId)
        if (storedPhoto == null || !storedPhoto.isUsableBy(userId, requestedAt)) {
            throw CustomException(ErrorCode.PHOTO_NOT_FOUND)
        }

        return storedPhoto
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
        val storedPhoto = storedPhotoRepository.findByIdForUpdate(photoId)
        if (storedPhoto == null || !storedPhoto.isUsableBy(userId, requestedAt)) {
            throw CustomException(ErrorCode.PHOTO_NOT_FOUND)
        }

        // 먼저 도착한 같은 요청이 이미 확정했으면 그대로 성공이다.
        if (storedPhoto.status == PhotoStatus.UPLOADED) {
            return true
        }

        // 실제 S3는 서명한 Content-Length와 다른 업로드를 거절한다. 그래도 다른 크기가 저장됐다면 쓸 수 없는 사진으로 정리한다.
        if (uploadedSizeBytes != storedPhoto.sizeBytes) {
            storedPhoto.discard()

            return false
        }

        storedPhoto.markUploaded()

        return true
    }
}
