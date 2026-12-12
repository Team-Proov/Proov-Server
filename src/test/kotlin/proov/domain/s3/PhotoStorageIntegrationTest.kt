package proov.domain.s3

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.springframework.mock.web.MockMultipartFile
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import proov.domain.s3.service.S3Service
import proov.domain.s3.service.PhotoStorageService
import java.util.UUID
import proov.domain.user.service.UserService
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.net.URI
import javax.imageio.ImageIO

class PhotoStorageIntegrationTest :
    FunSpec({
        test("S3 호환 저장소에 저장한 사진을 같은 회원 경로에서 원본 바이트와 MIME으로 읽는다") {
            val bucket = "proov-test-photos"
            val userId = "0AME79TYK0000"
            val users = mockk<UserService>()
            every { users.getById(userId) } returns mockk()
            val image = ByteArrayOutputStream().use {
                ImageIO.write(
                    BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB),
                    "png",
                    it,
                )
                it.toByteArray()
            }
            val file = MockMultipartFile("file", "camera.png", "image/png", image)
            GenericContainer("motoserver/moto:5.2.7").use { storage ->
                storage.withExposedPorts(5000).waitingFor(Wait.forHttp("/"))
                storage.start()
                S3Client.builder()
                    .endpointOverride(URI.create("http://${storage.host}:${storage.getMappedPort(5000)}"))
                    .region(Region.US_EAST_1)
                    .forcePathStyle(true)
                    .credentialsProvider(
                        StaticCredentialsProvider.create(
                            AwsBasicCredentials.create("test", "test"),
                        ),
                    )
                    .build().use { s3 ->
                        s3.createBucket { it.bucket(bucket) }
                        val storageService = mockk<PhotoStorageService>(relaxed = true)
                        every { storageService.reserve(userId) } returns UUID.randomUUID()
                        val uploaded = S3Service(users, s3, storageService, bucket).upload(userId, file)
                        val objectBytes = s3.getObjectAsBytes { it.bucket(bucket).key("photos/$userId/${uploaded.photoId}") }
                        objectBytes.response().contentType() shouldBe "image/png"
                        objectBytes.asByteArray().toList() shouldBe image.toList()
                    }
            }
        }
    })
