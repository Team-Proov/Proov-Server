package proov.config

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import software.amazon.awssdk.core.exception.SdkClientException
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.PutObjectResponse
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

    override fun serviceName(): String {
        return S3Client.SERVICE_NAME
    }

    override fun close() {
    }

    override fun putObject(
        putObjectRequest: PutObjectRequest,
        requestBody: RequestBody,
    ): PutObjectResponse {
        if (unavailable) {
            throw SdkClientException.create("S3 unavailable")
        }
        val content = requestBody.contentStreamProvider().newStream().use { it.readAllBytes() }
        objects[putObjectRequest.bucket() + "/" + putObjectRequest.key()] = FakeS3Object(content, putObjectRequest.contentType())

        return PutObjectResponse.builder().build()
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
    }
}

class FakeS3Object(
    val content: ByteArray,
    val contentType: String,
)
