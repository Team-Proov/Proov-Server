package proov.domain.s3.component

import org.slf4j.LoggerFactory
import org.springframework.core.io.InputStreamSource
import org.springframework.stereotype.Component
import proov.domain.s3.dto.PresignedImageUpload
import proov.domain.s3.enums.ImageContentType
import proov.global.config.S3Properties
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.http.ContentStreamProvider
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.Delete
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.HeadObjectRequest
import software.amazon.awssdk.services.s3.model.NoSuchKeyException
import software.amazon.awssdk.services.s3.model.ObjectIdentifier
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest
import java.time.Instant
import java.time.temporal.ChronoUnit

// S3 SDK 사용을 한곳에 모은다. 서비스는 버킷, 서명 방식, SDK 예외를 알지 못하고 객체 키와 정책 값만 넘긴다.
@Component
class ImageStorage(
    private val s3Client: S3Client,
    private val s3Presigner: S3Presigner,
    private val properties: S3Properties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // 서버가 받은 사진을 비공개 버킷에 저장한다. 저장에 실패하면 앱이 재시도할 수 있는 저장소 오류로 알린다.
    fun upload(
        objectKey: String,
        contentType: ImageContentType,
        contentLength: Long,
        content: InputStreamSource,
    ) {
        val putObjectRequest = PutObjectRequest.builder()
            .bucket(requireBucket())
            .key(objectKey)
            .contentType(contentType.mimeType)
            .build()

        // SDK가 전송을 재시도하면 파일을 처음부터 다시 읽도록 스트림을 매번 새로 연다.
        val contentProvider = ContentStreamProvider.fromInputStreamSupplier { content.inputStream }
        val requestBody = RequestBody.fromContentProvider(contentProvider, contentLength, contentType.mimeType)
        try {
            s3Client.putObject(putObjectRequest, requestBody)
        } catch (exception: SdkException) {
            throw CustomException(
                ErrorCode.IMAGE_STORAGE_UNAVAILABLE,
                cause = exception,
            )
        }
    }

    // 앱이 파일을 S3로 직접 보내는 PUT 주소에 서명한다. 서버가 가진 자격증명으로 계산만 하며 S3로 요청을 보내지 않는다.
    fun presignUpload(
        objectKey: String,
        contentType: ImageContentType,
        contentLength: Long,
        requestedAt: Instant,
    ): PresignedImageUpload {
        // Content-Type과 Content-Length를 서명에 넣어, 발급받은 것과 다른 형식이나 크기의 업로드를 S3가 거절하게 한다.
        val putObjectRequest = PutObjectRequest.builder()
            .bucket(requireBucket())
            .key(objectKey)
            .contentType(contentType.mimeType)
            .contentLength(contentLength)
            .build()
        val presignRequest = PutObjectPresignRequest.builder()
            .signatureDuration(properties.uploadUrlTtl)
            .putObjectRequest(putObjectRequest)
            .build()

        // 실행 역할이나 환경변수의 자격증명을 읽지 못한 경우다. 앱에는 재시도할 수 있는 저장소 오류로 알린다.
        val presignedRequest = try {
            s3Presigner.presignPutObject(presignRequest)
        } catch (exception: SdkException) {
            throw CustomException(
                ErrorCode.IMAGE_STORAGE_UNAVAILABLE,
                cause = exception,
            )
        }

        // 서명에 들어간 헤더는 앱이 같은 값으로 보내야 한다. Host는 주소에서 정해지므로 안내하지 않는다.
        val signedHeaderNames = presignedRequest.signedHeaders().keys
        val uploadUrl = presignedRequest.url().toString()
        val uploadHeaders = presignedRequest.httpRequest().headers()
            .filterKeys { it.lowercase() in signedHeaderNames && it.lowercase() != HOST_HEADER }
            .mapValues { it.value.joinToString(",") }

        // 서명에는 초 단위 시각이 들어간다. 안내한 만료가 실제 주소의 만료보다 늦지 않게 요청 시각의 초 미만을 버린다.
        val expiresAt = requestedAt.truncatedTo(ChronoUnit.SECONDS).plus(properties.uploadUrlTtl)

        return PresignedImageUpload.of(uploadUrl, uploadHeaders, expiresAt)
    }

    // 앱이 올렸다고 알린 객체가 실제로 있는지 S3에 확인하고 저장된 크기를 반환한다. 객체가 없으면 null이다.
    fun findObjectSize(
        objectKey: String,
    ): Long? {
        val headObjectRequest = HeadObjectRequest.builder().bucket(requireBucket()).key(objectKey).build()

        return try {
            s3Client.headObject(headObjectRequest).contentLength()
        } catch (exception: NoSuchKeyException) {
            null
        } catch (exception: SdkException) {
            throw CustomException(
                ErrorCode.IMAGE_STORAGE_UNAVAILABLE,
                cause = exception,
            )
        }
    }

    // 비공개 버킷의 사진을 앱이 잠시 내려받을 수 있는 GET 주소에 서명한다. S3로 요청을 보내지 않는다.
    fun presignView(
        objectKey: String,
    ): String {
        val getObjectRequest = GetObjectRequest.builder().bucket(requireBucket()).key(objectKey).build()
        val presignRequest = GetObjectPresignRequest.builder()
            .signatureDuration(properties.viewUrlTtl)
            .getObjectRequest(getObjectRequest)
            .build()

        return try {
            s3Presigner.presignGetObject(presignRequest).url().toString()
        } catch (exception: SdkException) {
            throw CustomException(
                ErrorCode.IMAGE_STORAGE_UNAVAILABLE,
                cause = exception,
            )
        }
    }

    // 여러 객체를 요청 한 번으로 지우고 실제로 지워진 키만 반환한다. 이미 없는 객체도 S3는 지워진 것으로 응답한다.
    fun deleteObjects(
        objectKeys: List<String>,
    ): Set<String> {
        val objectIdentifiers = objectKeys.map { ObjectIdentifier.builder().key(it).build() }
        val deleteObjectsRequest = DeleteObjectsRequest.builder()
            .bucket(requireBucket())
            .delete(Delete.builder().objects(objectIdentifiers).build())
            .build()

        val deleteObjectsResponse = try {
            s3Client.deleteObjects(deleteObjectsRequest)
        } catch (exception: SdkException) {
            throw CustomException(
                ErrorCode.IMAGE_STORAGE_UNAVAILABLE,
                cause = exception,
            )
        }

        // 권한이나 객체 잠금 때문에 일부 키만 실패해도 S3는 200으로 응답하고 키별 오류를 따로 담는다.
        // 실패한 사진은 반환값에서 빠져 다음 주기에 다시 시도한다. 원인을 알 수 있게 회원 ID가 든 키 대신 오류 코드별 건수만 남긴다.
        val deleteErrors = deleteObjectsResponse.errors()
        if (deleteErrors.isNotEmpty()) {
            val errorCountsByCode = deleteErrors.groupingBy { it.code() }.eachCount()
            log.warn(
                "사진 {}건의 S3 삭제에 실패해 다음 주기에 다시 시도합니다. 오류 코드별 건수: {}",
                deleteErrors.size,
                errorCountsByCode,
            )
        }

        return deleteObjectsResponse.deleted().map { it.key() }.toSet()
    }

    // 버킷을 설정하지 않은 환경이면 503 오류를 던진다. 서비스가 사진 기록을 저장하기 전에 확인해 쓰지 못할 기록을 남기지 않는다.
    fun checkAvailable() {
        requireBucket()
    }

    // 버킷을 설정하지 않은 환경에서는 S3를 호출하거나 쓸 수 없는 주소를 만들지 않는다.
    private fun requireBucket(): String {
        if (properties.bucket.isBlank()) {
            throw CustomException(ErrorCode.IMAGE_STORAGE_UNAVAILABLE)
        }

        return properties.bucket
    }

    companion object {
        private const val HOST_HEADER = "host"
    }
}
