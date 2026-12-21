package proov.domain.s3.service

import io.hypersistence.tsid.TSID
import org.springframework.stereotype.Service
import org.springframework.web.multipart.MultipartFile
import proov.domain.s3.component.ImageFileValidator
import proov.domain.s3.component.ImageStorage
import proov.domain.s3.dto.command.IssueImageUploadUrlCommand
import proov.domain.s3.dto.response.ImageUploadResponse
import proov.domain.s3.dto.response.ImageUploadUrlResponse
import proov.domain.s3.enums.ImageContentType
import proov.domain.s3.policy.ImageUploadPolicy
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Instant

// 사진을 받아 저장하거나 앱이 직접 올릴 주소를 발급한다. 두 방식이 같은 형식·크기 정책과 객체 키 규칙을 쓴다.
@Service
class S3Service(
    private val imageStorage: ImageStorage,
) {
    fun uploadImage(
        userId: String,
        file: MultipartFile,
    ): ImageUploadResponse {
        // 형식과 크기가 정책에 맞고 실제로 디코딩되는 사진만 저장한다.
        val contentType = ImageFileValidator.validate(file)

        val imageId = generateImageId()
        val imageKey = ImageUploadPolicy.objectKey(userId, imageId, contentType)
        imageStorage.upload(imageKey, contentType, file.size, file)

        return ImageUploadResponse.of(imageId, contentType, file.size)
    }

    fun issueImageUploadUrl(
        userId: String,
        command: IssueImageUploadUrlCommand,
        requestedAt: Instant,
    ): ImageUploadUrlResponse {
        // 사진이 아닌 파일과 10MB를 넘는 파일은 앱이 안내 문구를 구분하도록 서로 다른 코드로 거절한다.
        // 두 조건이 겹치면 형식 안내를 우선한다.
        val contentType = ImageContentType.fromMimeType(command.contentType)
            ?: throw CustomException(ErrorCode.IMAGE_TYPE_NOT_SUPPORTED)
        if (command.contentLength > ImageUploadPolicy.MAX_SIZE_BYTES) {
            throw CustomException(ErrorCode.IMAGE_SIZE_EXCEEDED)
        }

        val imageId = generateImageId()
        val imageKey = ImageUploadPolicy.objectKey(userId, imageId, contentType)
        val presignedUpload = imageStorage.presignUpload(imageKey, contentType, command.contentLength, requestedAt)

        return ImageUploadUrlResponse.of(imageId, presignedUpload)
    }

    // 요청마다 새 ID로 키를 만들어 같은 회원의 다른 사진을 덮어쓰지 않게 한다. 원본 파일 이름은 쓰지 않는다.
    private fun generateImageId(): String {
        return TSID.Factory.getTsid().toString()
    }
}
