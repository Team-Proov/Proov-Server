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
import java.util.UUID

@Service
class S3Service(
    private val userService: UserService,
    private val s3Client: S3Client,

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

        // 첨부 전에는 소유 회원별 임시 경로에 둔다. 원본 파일명은 객체 키에 포함하지 않는다.
        val photoId = UUID.randomUUID()
        val request = PutObjectRequest.builder()
            .bucket(bucket)
            .key("pending/photos/$userId/$photoId")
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

        return PhotoUploadResponse(photoId, contentType, file.size)
    }
}
