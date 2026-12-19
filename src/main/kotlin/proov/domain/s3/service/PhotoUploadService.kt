package proov.domain.s3.service

import io.hypersistence.tsid.TSID
import org.springframework.stereotype.Service
import org.springframework.web.multipart.MultipartFile
import proov.domain.s3.component.PhotoFileValidator
import proov.domain.s3.component.PhotoStorage
import proov.domain.s3.dto.command.IssuePhotoUploadUrlCommand
import proov.domain.s3.dto.response.PhotoUploadResponse
import proov.domain.s3.dto.response.PhotoUploadUrlResponse
import proov.domain.s3.enums.PhotoContentType
import proov.domain.s3.policy.PhotoUploadPolicy
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Instant

// 사진을 받아 저장하거나 앱이 직접 올릴 주소를 발급한다. 두 방식이 같은 형식·크기 정책과 객체 키 규칙을 쓴다.
@Service
class PhotoUploadService(
    private val photoStorage: PhotoStorage,
) {
    fun uploadPhoto(
        userId: String,
        file: MultipartFile,
    ): PhotoUploadResponse {
        // 형식과 크기가 정책에 맞고 실제로 디코딩되는 사진만 저장한다.
        val contentType = PhotoFileValidator.validate(file)

        val photoId = generatePhotoId()
        val photoKey = PhotoUploadPolicy.objectKey(userId, photoId, contentType)
        photoStorage.upload(photoKey, contentType, file.size, file)

        return PhotoUploadResponse.of(photoId, contentType, file.size)
    }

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

        val photoId = generatePhotoId()
        val photoKey = PhotoUploadPolicy.objectKey(userId, photoId, contentType)
        val presignedUpload = photoStorage.presignUpload(photoKey, contentType, command.contentLength, requestedAt)

        return PhotoUploadUrlResponse.of(photoId, presignedUpload)
    }

    // 요청마다 새 ID로 키를 만들어 같은 회원의 다른 사진을 덮어쓰지 않게 한다. 원본 파일 이름은 쓰지 않는다.
    private fun generatePhotoId(): String {
        return TSID.Factory.getTsid().toString()
    }
}
