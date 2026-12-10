package proov.domain.s3.service

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.springframework.web.multipart.MultipartFile
import proov.domain.s3.component.PhotoFileValidator
import proov.domain.s3.dto.response.PhotoUploadResponse
import proov.domain.user.service.UserService
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.http.ContentStreamProvider
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.PutObjectRequest

@Service
class S3Service(
    private val userService: UserService,
    private val s3Client: S3Client,
    private val storage: PhotoStorageService,

    @param:Value("\${proov.s3.bucket:}") private val bucket: String,
) {
    fun upload(
        userId: String,
        file: MultipartFile,
    ): PhotoUploadResponse {
        userService.getById(userId)
        val contentType = PhotoFileValidator.validate(file)

        // 저장 대상이 없는 환경에서는 성공 응답이나 임시 사진 ID를 만들지 않는다.
        if (bucket.isBlank()) {
            throw CustomException(ErrorCode.SERVICE_UNAVAILABLE)
        }

        // 객체의 위치는 첨부 전후 동일하다. 메타데이터가 보존할 대상과 만료 대상을 구분한다.
        val photoId = storage.reserve(userId)
        val request = PutObjectRequest.builder()
            .bucket(bucket)
            .key(photoObjectKey(userId, photoId))
            .contentType(contentType)
            .ifNoneMatch("*")
            .build()
        try {
            // SDK가 전송을 재시도하면 multipart 파일을 처음부터 다시 읽는다.
            val streams = ContentStreamProvider.fromInputStreamSupplier { file.inputStream }
            s3Client.putObject(
                request,
                RequestBody.fromContentProvider(streams, file.size, contentType),
            )
        } catch (exception: SdkException) {
            throw CustomException(
                ErrorCode.SERVICE_UNAVAILABLE,
                cause = exception,
            )
        }

        storage.markUploaded(userId, photoId)

        return PhotoUploadResponse(photoId, contentType, file.size)
    }
}
