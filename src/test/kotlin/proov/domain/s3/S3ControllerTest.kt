package proov.domain.s3

import com.ninjasquad.springmockk.MockkBean
import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.slot
import io.mockk.verify
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import proov.common.IntegrationSpec
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.user.repository.UserRepository
import software.amazon.awssdk.core.exception.SdkClientException
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.PutObjectResponse
import tools.jackson.databind.json.JsonMapper
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.UUID
import javax.imageio.ImageIO

@ApplyExtension(SpringExtension::class)
@TestPropertySource(properties = ["proov.s3.bucket=proov-test-photos"])
class S3ControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val users: UserRepository,
    @Autowired private val json: JsonMapper,
) : IntegrationSpec() {
    @field:MockkBean
    private lateinit var s3: S3Client

    init {
        beforeTest { clearMocks(s3) }

        test("로그인이 필요한 사진 경로는 인증 없이 저장소를 사용하지 않는다") {
            mockMvc.perform(multipart(PATH).file(imageFile())).andReturn().response.status shouldBe 401
            verify(exactly = 0) {
                s3.putObject(
                    any<PutObjectRequest>(),
                    any<RequestBody>(),
                )
            }
        }

        test("회원의 JPEG를 원본 이름과 무관한 비공개 키에 저장하고 사진 식별자를 반환한다") {
            val member = member()
            val file = imageFile("..\\camera.JPEG", "image/jpeg", "jpeg")
            val request = slot<PutObjectRequest>()
            val body = slot<RequestBody>()
            every {
                s3.putObject(
                    capture(request),
                    capture(body),
                )
            } returns PutObjectResponse.builder().build()

            val response = mockMvc.perform(multipart(PATH).file(file).with(jwt().jwt { it.subject(member.id) })).andReturn().response
            response.status shouldBe 201
            val data = json.readTree(response.contentAsString).path("data")
            val photoId = UUID.fromString(data.path("photoId").asString())
            data.path("contentType").asString() shouldBe "image/jpeg"
            data.path("sizeBytes").asLong() shouldBe file.size
            request.captured.bucket() shouldBe "proov-test-photos"
            request.captured.key() shouldBe "pending/photos/${member.id}/$photoId"
            request.captured.ifNoneMatch() shouldBe "*"
            body.captured.contentStreamProvider().newStream().use { it.readAllBytes().contentEquals(file.bytes) } shouldBe true
        }

        test("확장자와 MIME 또는 이미지 포맷이 다르면 S3를 호출하지 않는다") {
            val member = member()
            val images = listOf(
                imageFile("image.png.exe"),
                imageFile("image.jpg", "image/jpeg", "png"),
                imageFile("image.png", "image/jpeg"),
                MockMultipartFile(
                    "file",
                    "image.jpg",
                    "image/jpeg",
                    "text".toByteArray(),
                ),
            )
            for (file in images) {
                val response = mockMvc.perform(multipart(PATH).file(file).with(jwt().jwt { it.subject(member.id) })).andReturn().response
                response.status shouldBe 415
            }
            verify(exactly = 0) {
                s3.putObject(
                    any<PutObjectRequest>(),
                    any<RequestBody>(),
                )
            }
        }

        test("사진 두 장을 한꺼번에 보내면 저장하지 않고 400을 응답한다") {
            val member = member()
            val extra = MockMultipartFile("other", "extra.png", "image/png", imageFile().bytes)
            for (secondFile in listOf(imageFile(), extra)) {
                val upload = multipart(PATH).file(imageFile()).file(secondFile).with(jwt().jwt { it.subject(member.id) })
                val response = mockMvc.perform(upload).andReturn().response
                response.status shouldBe 400
                json.readTree(response.contentAsString).path("code").asString() shouldBe "INVALID_INPUT"
            }
            verify(exactly = 0) {
                s3.putObject(
                    any<PutObjectRequest>(),
                    any<RequestBody>(),
                )
            }
        }

        test("OpenAPI의 multipart file 필드는 사진 한 장으로 선언한다") {
            val response = mockMvc.get("/v3/api-docs").andReturn().response
            response.status shouldBe 200
            val upload = json.readTree(response.contentAsString).path("paths").path(PATH).path("post")
            val schema = upload.path("requestBody").path("content").path("multipart/form-data").path("schema")
            schema.path("properties").path("file").path("type").asString() shouldBe "string"
        }

        test("S3 전송이 실패하면 사진 식별자 대신 503을 응답한다") {
            val member = member()
            every {
                s3.putObject(
                    any<PutObjectRequest>(),
                    any<RequestBody>(),
                )
            } throws SdkClientException.create("Storage unavailable")
            val response = mockMvc.perform(multipart(PATH).file(imageFile()).with(jwt().jwt { it.subject(member.id) })).andReturn().response
            response.status shouldBe 503
            json.readTree(response.contentAsString).path("code").asString() shouldBe "SERVICE_UNAVAILABLE"
        }
    }

    private fun member(): User {
        val subject = UUID.randomUUID().toString()
        val nickname = subject.take(8)

        return users.saveAndFlush(
            User.create(SocialProvider.APPLE, subject, nickname, nickname),
        )
    }

    companion object {
        private const val PATH = "/api/v1/s3/photos"

        private fun imageFile(
            name: String = "camera.png",
            type: String = MediaType.IMAGE_PNG_VALUE,
            format: String = "png",
        ): MockMultipartFile {
            val bytes = ByteArrayOutputStream().use {
                ImageIO.write(
                    BufferedImage(5, 4, BufferedImage.TYPE_INT_RGB),
                    format,
                    it,
                )
                it.toByteArray()
            }

            return MockMultipartFile("file", name, type, bytes)
        }
    }
}
