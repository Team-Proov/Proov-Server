package proov.config

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.transaction.support.TransactionSynchronizationManager
import software.amazon.awssdk.core.ResponseInputStream
import software.amazon.awssdk.core.exception.SdkClientException
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse
import software.amazon.awssdk.services.s3.model.DeletedObject
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.GetObjectResponse
import software.amazon.awssdk.services.s3.model.NoSuchKeyException
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.PutObjectResponse
import software.amazon.awssdk.services.s3.model.S3Error
import java.io.ByteArrayInputStream
import java.util.concurrent.ConcurrentHashMap

// 테스트가 실제 AWS를 호출하지 않도록 운영 S3Client 대신 메모리에 객체를 두는 대역을 주입한다.
@TestConfiguration(proxyBeanMethods = false)
class FakeS3Config {
    @Bean
    // 같은 타입의 운영 S3Client보다 우선 주입한다.
    @Primary
    fun fakeS3Client(): FakeS3Client {
        return FakeS3Client()
    }

    companion object {
        init {
            // 업로드 주소 서명은 네트워크 호출 없이 계산한다. SDK 기본 자격증명 체인이 가장 먼저 읽는 JVM 속성에
            // 실제 AWS에서 통하지 않는 가짜 키를 넣는다.
            System.setProperty("aws.accessKeyId", "test-access-key")
            System.setProperty("aws.secretAccessKey", "test-secret-key")
        }
    }
}

class FakeS3Client : S3Client {
    private val objects = ConcurrentHashMap<String, FakeS3Object>()

    // true이면 모든 요청이 SDK의 연결 실패와 같은 예외로 끝난다.
    @Volatile
    var unavailable = false

    // 객체의 실제 크기와 별개로 전송 중단이나 두 완료 요청이 동시에 읽는 상황을 재현한다.
    @Volatile
    var readContent: ((ByteArray) -> ByteArray)? = null

    // 요청은 200이지만 일부 객체만 권한 문제로 삭제되지 않는 경우를 재현한다.
    var blockedDeleteKeys: Set<String> = emptySet()

    override fun serviceName(): String {
        return S3Client.SERVICE_NAME
    }

    override fun close() {
    }

    override fun putObject(
        putObjectRequest: PutObjectRequest,
        requestBody: RequestBody,
    ): PutObjectResponse {
        failIfUnavailable()
        val content = requestBody.contentStreamProvider().newStream().use { it.readAllBytes() }
        put(putObjectRequest.bucket(), putObjectRequest.key(), content, putObjectRequest.contentType())

        return PutObjectResponse.builder().build()
    }

    // 직접 업로드 완료 확인은 행 잠금을 잡기 전에 S3에서 파일을 읽어야 한다.
    override fun getObject(
        getObjectRequest: GetObjectRequest,
    ): ResponseInputStream<GetObjectResponse> {
        check(!TransactionSynchronizationManager.isActualTransactionActive())
        failIfUnavailable()
        val stored = find(getObjectRequest.bucket(), getObjectRequest.key())
            ?: throw NoSuchKeyException.builder().message("Not Found").build()
        val content = readContent?.invoke(stored.content) ?: stored.content
        val response = GetObjectResponse.builder()
            .contentLength(stored.content.size.toLong())
            .contentType(stored.contentType)
            .build()

        return ResponseInputStream(response, ByteArrayInputStream(content))
    }

    override fun deleteObjects(
        deleteObjectsRequest: DeleteObjectsRequest,
    ): DeleteObjectsResponse {
        failIfUnavailable()
        check(!TransactionSynchronizationManager.isActualTransactionActive())
        val keys = deleteObjectsRequest.delete().objects().map { it.key() }
        val (blocked, deletable) = keys.partition { it in blockedDeleteKeys }
        deletable.forEach { objects.remove(deleteObjectsRequest.bucket() + "/" + it) }

        return DeleteObjectsResponse.builder()
            .deleted(deletable.map { DeletedObject.builder().key(it).build() })
            .errors(blocked.map { S3Error.builder().key(it).code("AccessDenied").build() })
            .build()
    }

    // 앱이 업로드 주소로 직접 올린 객체를 흉내 낸다.
    fun put(
        bucket: String,
        key: String,
        content: ByteArray,
        contentType: String,
    ) {
        objects["$bucket/$key"] = FakeS3Object(content, contentType)
    }

    fun find(
        bucket: String,
        key: String,
    ): FakeS3Object? {
        return objects["$bucket/$key"]
    }

    fun objectCount(): Int {
        return objects.size
    }

    // 이전 테스트가 남긴 객체와 장애 설정을 지운다.
    fun reset() {
        objects.clear()
        unavailable = false
        readContent = null
        blockedDeleteKeys = emptySet()
    }

    private fun failIfUnavailable() {
        if (unavailable) {
            throw SdkClientException.create("S3 unavailable")
        }
    }
}

class FakeS3Object(
    val content: ByteArray,
    val contentType: String,
)
