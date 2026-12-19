package proov.domain.s3.controller

import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldMatch
import jakarta.persistence.EntityManager
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockMultipartFile
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.transaction.support.TransactionTemplate
import proov.common.IntegrationSpec
import proov.config.AdjustableClock
import proov.config.AdjustableClockConfig
import proov.config.FakeS3Client
import proov.config.FakeS3Config
import proov.domain.s3.policy.PhotoUploadPolicy
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.URI
import java.nio.ByteBuffer
import java.time.Duration
import java.time.Instant
import java.util.zip.CRC32
import javax.imageio.ImageIO

@ApplyExtension(SpringExtension::class)
@Import(AdjustableClockConfig::class, FakeS3Config::class)
@TestPropertySource(properties = ["proov.s3.bucket=proov-test-photos"])
class PhotoControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val transaction: TransactionTemplate,
    @Autowired private val entityManager: EntityManager,
    @Autowired private val clock: AdjustableClock,
    @Autowired private val fakeS3: FakeS3Client,
) : IntegrationSpec() {
    private val bucket = "proov-test-photos"
    private val photosPath = "/api/v1/s3/photos"
    private val uploadUrlPath = "/api/v1/s3/photos/upload-url"

    init {
        beforeEach {
            fakeS3.reset()
            clock.reset(Instant.parse("2026-12-12T03:00:00.750Z"))
        }

        context("POST /api/v1/s3/photos") {
            test("JPEG를 원본 파일 이름과 무관한 회원별 키에 저장하고 사진 ID와 형식, 크기를 반환한다") {
                val userId = createUser()
                val photo = imageBytes("jpeg")
                val response = uploadPhoto(userId, MockMultipartFile("file", "..\\camera.JPEG", "image/jpeg", photo))
                response.status shouldBe 201
                val uploaded = data(response)
                uploaded.properties().map { it.key }.toSet() shouldBe setOf("photoId", "contentType", "sizeBytes")

                val photoId = uploaded.path("photoId").asString()
                photoId shouldMatch Regex("[0-9A-Z]{13}")
                uploaded.path("contentType").asString() shouldBe "image/jpeg"
                uploaded.path("sizeBytes").asLong() shouldBe photo.size.toLong()
                val stored = fakeS3.find(bucket, "photos/$userId/$photoId.jpg")!!
                stored.contentType shouldBe "image/jpeg"
                stored.content.contentEquals(photo) shouldBe true
                fakeS3.objectCount() shouldBe 1
            }

            test("PNG는 png 확장자의 키에 저장하고 요청마다 새 사진 ID를 만든다") {
                val userId = createUser()
                val file = MockMultipartFile("file", "photo.png", "IMAGE/PNG", imageBytes("png"))

                val firstId = data(uploadPhoto(userId, file)).path("photoId").asString()
                val secondId = data(uploadPhoto(userId, file)).path("photoId").asString()

                firstId shouldNotBe secondId
                fakeS3.find(bucket, "photos/$userId/$firstId.png")!!.contentType shouldBe "image/png"
                fakeS3.find(bucket, "photos/$userId/$secondId.png") shouldNotBe null
            }

            test("허용하지 않는 형식이거나 확장자, 헤더, 실제 내용의 형식이 서로 다르면 415 PHOTO_TYPE_NOT_SUPPORTED로 거절한다") {
                val userId = createUser()
                val files = listOf(
                    MockMultipartFile("file", "photo.gif", "image/gif", imageBytes("gif")),
                    MockMultipartFile("file", "photo.png.exe", "image/png", imageBytes("png")),
                    MockMultipartFile("file", "photo.jpg", "image/jpeg", imageBytes("png")),
                    MockMultipartFile("file", "photo.png", "image/jpeg", imageBytes("png")),
                    MockMultipartFile("file", "photo.jpg", "image/jpeg", "text".toByteArray()),
                    MockMultipartFile("file", "photo.jpg", null, imageBytes("jpeg")),
                )
                for (file in files) {
                    val response = uploadPhoto(userId, file)
                    response.status shouldBe 415
                    code(response) shouldBe "PHOTO_TYPE_NOT_SUPPORTED"
                }
                fakeS3.objectCount() shouldBe 0
            }

            test("중간에 잘린 사진은 400 PHOTO_FILE_DAMAGED로, 빈 파일은 400 INVALID_INPUT으로 거절한다") {
                val userId = createUser()
                val png = imageBytes("png")
                val jpeg = imageBytes("jpeg", 64, 64)
                val damagedFiles = listOf(
                    MockMultipartFile("file", "photo.png", "image/png", png.copyOf(png.size - 5)),
                    MockMultipartFile("file", "photo.png", "image/png", png.copyOf(png.size / 2)),
                    MockMultipartFile("file", "photo.jpg", "image/jpeg", jpeg.copyOf(jpeg.size / 2)),
                )
                for (file in damagedFiles) {
                    val response = uploadPhoto(userId, file)
                    response.status shouldBe 400
                    code(response) shouldBe "PHOTO_FILE_DAMAGED"
                }

                val empty = uploadPhoto(userId, MockMultipartFile("file", "photo.png", "image/png", ByteArray(0)))
                empty.status shouldBe 400
                code(empty) shouldBe "INVALID_INPUT"
                fakeS3.objectCount() shouldBe 0
            }

            test("정확히 10,000,000바이트인 사진은 저장하고 1바이트라도 넘으면 413 PHOTO_SIZE_EXCEEDED로 거절한다") {
                val userId = createUser()
                PhotoUploadPolicy.MAX_SIZE_BYTES shouldBe 10_000_000L
                val boundary = pngOfSize(10_000_000)

                val accepted = uploadPhoto(userId, MockMultipartFile("file", "photo.png", "image/png", boundary))
                accepted.status shouldBe 201
                data(accepted).path("sizeBytes").asLong() shouldBe 10_000_000L

                val exceeded = uploadPhoto(userId, MockMultipartFile("file", "photo.png", "image/png", boundary.copyOf(10_000_001)))
                exceeded.status shouldBe 413
                code(exceeded) shouldBe "PHOTO_SIZE_EXCEEDED"
                fakeS3.objectCount() shouldBe 1
            }

            test("한 변이나 전체 픽셀 수가 너무 큰 사진은 디코딩하지 않고 413 PHOTO_RESOLUTION_EXCEEDED로 거절한다") {
                val userId = createUser()
                for ((width, height) in listOf(10_000 to 10_000, 20_000 to 2)) {
                    val response = uploadPhoto(userId, MockMultipartFile("file", "photo.png", "image/png", pngDeclaring(width, height)))
                    response.status shouldBe 413
                    code(response) shouldBe "PHOTO_RESOLUTION_EXCEEDED"
                }
                fakeS3.objectCount() shouldBe 0
            }

            test("사진을 두 장 보내거나 file이 아닌 이름으로 함께 보내면 저장하지 않고 400 INVALID_INPUT으로 거절한다") {
                val userId = createUser()
                val file = MockMultipartFile("file", "photo.png", "image/png", imageBytes("png"))
                val extraFiles = listOf(file, MockMultipartFile("other", "extra.png", "image/png", imageBytes("png")))
                for (extraFile in extraFiles) {
                    val request = multipart(photosPath).file(file).file(extraFile).with(jwt().jwt { it.subject(userId) })
                    val response = mockMvc.perform(request).andReturn().response
                    response.status shouldBe 400
                    code(response) shouldBe "INVALID_INPUT"
                }
                fakeS3.objectCount() shouldBe 0
            }

            test("S3 저장이 실패하면 사진 ID 대신 503 PHOTO_STORAGE_UNAVAILABLE로 응답한다") {
                val userId = createUser()
                fakeS3.unavailable = true

                val response = uploadPhoto(userId, MockMultipartFile("file", "photo.png", "image/png", imageBytes("png")))

                response.status shouldBe 503
                code(response) shouldBe "PHOTO_STORAGE_UNAVAILABLE"
            }

            test("로그인하지 않았거나 토큰의 회원이 없으면 401로 거절하고 저장하지 않는다") {
                val file = MockMultipartFile("file", "photo.png", "image/png", imageBytes("png"))

                uploadPhoto(null, file).status shouldBe 401
                uploadPhoto("0000000000000", file).status shouldBe 401
                fakeS3.objectCount() shouldBe 0
            }

            test("API 문서의 multipart 요청은 사진 한 장을 담는 file 필드로 선언한다") {
                val response = mockMvc.perform(get("/v3/api-docs")).andReturn().response
                response.status shouldBe 200
                val upload = jsonMapper.readTree(response.contentAsByteArray).path("paths").path(photosPath).path("post")
                val schema = upload.path("requestBody").path("content").path("multipart/form-data").path("schema")

                schema.path("properties").path("file").path("type").asString() shouldBe "string"
            }
        }

        context("POST /api/v1/s3/photos/upload-url") {
            test("사진 ID와 S3에 직접 올릴 주소, 보내야 하는 헤더, 초 단위 만료 시각을 반환하고 서버는 아무것도 저장하지 않는다") {
                val userId = createUser()
                val response = issueUploadUrl(userId, mapOf("contentType" to "image/jpeg", "contentLength" to 482_113))
                response.status shouldBe 201
                val issued = data(response)
                issued.properties().map { it.key }.toSet() shouldBe setOf("photoId", "uploadUrl", "uploadHeaders", "expiresAt")

                val photoId = issued.path("photoId").asString()
                photoId shouldMatch Regex("[0-9A-Z]{13}")
                val uploadUrl = URI.create(issued.path("uploadUrl").asString())
                uploadUrl.scheme shouldBe "https"
                uploadUrl.host shouldBe "proov-test-photos.s3.ap-northeast-2.amazonaws.com"
                uploadUrl.path shouldBe "/photos/$userId/$photoId.jpg"
                val signature = queryParameters(uploadUrl)
                signature["X-Amz-Expires"] shouldBe "600"
                signature["X-Amz-SignedHeaders"] shouldBe "content-length;content-type;host"
                signature["X-Amz-Credential"]?.startsWith("test-access-key/") shouldBe true

                val uploadHeaders = issued.path("uploadHeaders")
                uploadHeaders.properties().map { it.key }.toSet() shouldBe setOf("Content-Type", "Content-Length")
                uploadHeaders.path("Content-Type").asString() shouldBe "image/jpeg"
                uploadHeaders.path("Content-Length").asString() shouldBe "482113"
                issued.path("expiresAt").asString() shouldBe "2026-12-12T03:10:00Z"
                fakeS3.objectCount() shouldBe 0
            }

            test("PNG는 대소문자와 관계없이 받고 확장자와 서명할 형식을 표준 값으로 맞춘다") {
                val userId = createUser()
                val issued = data(issueUploadUrl(userId, mapOf("contentType" to "IMAGE/PNG", "contentLength" to 1)))

                URI.create(issued.path("uploadUrl").asString()).path shouldBe "/photos/$userId/${issued.path("photoId").asString()}.png"
                issued.path("uploadHeaders").path("Content-Type").asString() shouldBe "image/png"
            }

            test("같은 회원이 다시 요청하면 이전 사진을 덮어쓰지 않도록 새 사진 ID를 발급한다") {
                val userId = createUser()
                val request = mapOf("contentType" to "image/jpeg", "contentLength" to 1_000)

                val firstId = data(issueUploadUrl(userId, request)).path("photoId").asString()
                val secondId = data(issueUploadUrl(userId, request)).path("photoId").asString()

                firstId shouldNotBe secondId
            }

            test("요청 시각이 흐르면 만료 시각도 설정한 유효 시간만큼 뒤로 옮긴다") {
                val userId = createUser()
                clock.advance(Duration.ofSeconds(90))
                val issued = data(issueUploadUrl(userId, mapOf("contentType" to "image/png", "contentLength" to 1_000)))

                issued.path("expiresAt").asString() shouldBe "2026-12-12T03:11:30Z"
            }

            test("JPEG와 PNG가 아닌 형식은 415 PHOTO_TYPE_NOT_SUPPORTED로 거절한다") {
                val userId = createUser()
                for (contentType in listOf("image/gif", "image/webp", "image/heic", "image/jpg", "application/pdf", "image/jpeg; charset=binary")) {
                    val response = issueUploadUrl(userId, mapOf("contentType" to contentType, "contentLength" to 1_000))
                    response.status shouldBe 415
                    code(response) shouldBe "PHOTO_TYPE_NOT_SUPPORTED"
                }
            }

            test("정확히 10,000,000바이트까지 발급하고 1바이트라도 넘으면 413 PHOTO_SIZE_EXCEEDED로 거절한다") {
                val userId = createUser()
                val boundary = issueUploadUrl(userId, mapOf("contentType" to "image/jpeg", "contentLength" to 10_000_000))
                boundary.status shouldBe 201
                data(boundary).path("uploadHeaders").path("Content-Length").asString() shouldBe "10000000"

                val exceeded = issueUploadUrl(userId, mapOf("contentType" to "image/jpeg", "contentLength" to 10_000_001))
                exceeded.status shouldBe 413
                code(exceeded) shouldBe "PHOTO_SIZE_EXCEEDED"
            }

            test("형식과 크기가 모두 맞지 않으면 형식 오류를 먼저 안내한다") {
                val response = issueUploadUrl(createUser(), mapOf("contentType" to "video/mp4", "contentLength" to 10_000_001))

                code(response) shouldBe "PHOTO_TYPE_NOT_SUPPORTED"
            }

            test("필드가 빠졌거나 비어 있고 크기가 1바이트 미만이면 400 INVALID_INPUT으로 거절한다") {
                val userId = createUser()
                val invalidRequests = listOf<Map<String, Any?>>(
                    emptyMap(),
                    mapOf("contentType" to "image/jpeg"),
                    mapOf("contentLength" to 1_000),
                    mapOf("contentType" to null, "contentLength" to 1_000),
                    mapOf("contentType" to " ", "contentLength" to 1_000),
                    mapOf("contentType" to "image/jpeg", "contentLength" to null),
                    mapOf("contentType" to "image/jpeg", "contentLength" to 0),
                    mapOf("contentType" to "image/jpeg", "contentLength" to -1),
                    mapOf("contentType" to "image/jpeg", "contentLength" to "big"),
                )
                for (request in invalidRequests) {
                    val response = issueUploadUrl(userId, request)
                    response.status shouldBe 400
                    code(response) shouldBe "INVALID_INPUT"
                }
            }

            test("로그인하지 않았거나 토큰의 회원이 없으면 401로 거절한다") {
                val request = mapOf("contentType" to "image/jpeg", "contentLength" to 1_000)

                issueUploadUrl(null, request).status shouldBe 401
                issueUploadUrl("0000000000000", request).status shouldBe 401
            }
        }
    }

    private fun uploadPhoto(
        userId: String?,
        file: MockMultipartFile,
    ): MockHttpServletResponse {
        val builder = multipart(photosPath).file(file)
        if (userId != null) {
            builder.with(jwt().jwt { it.subject(userId) })
        }

        return mockMvc.perform(builder).andReturn().response
    }

    private fun issueUploadUrl(
        userId: String?,
        body: Map<String, Any?>,
    ): MockHttpServletResponse {
        val builder = post(uploadUrlPath).contentType(MediaType.APPLICATION_JSON).content(jsonMapper.writeValueAsBytes(body))
        if (userId != null) {
            builder.with(jwt().jwt { it.subject(userId) })
        }

        return mockMvc.perform(builder).andReturn().response
    }

    private fun data(
        response: MockHttpServletResponse,
    ): JsonNode {
        return jsonMapper.readTree(response.contentAsByteArray).path("data")
    }

    private fun code(
        response: MockHttpServletResponse,
    ): String {
        return jsonMapper.readTree(response.contentAsByteArray).path("code").asString()
    }

    private fun queryParameters(
        uri: URI,
    ): Map<String, String> {
        return uri.query.split("&").associate { it.substringBefore("=") to it.substringAfter("=") }
    }

    private fun createUser(): String {
        return transaction.execute {
            val user = User.create(SocialProvider.KAKAO, "photo-user", "사진회원")
            entityManager.persist(user)

            user.id
        }
    }

    private fun imageBytes(
        format: String,
        width: Int = 5,
        height: Int = 4,
    ): ByteArray {
        val output = ByteArrayOutputStream()
        ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), format, output)

        return output.toByteArray()
    }

    // 마지막 IEND 청크 앞에 디코더가 무시하는 부가 청크를 넣어 실제 PNG를 원하는 바이트 수로 만든다.
    private fun pngOfSize(
        totalBytes: Int,
    ): ByteArray {
        val png = imageBytes("png")
        val endChunkStart = png.size - PNG_END_CHUNK_BYTES
        val chunkType = "paDd".toByteArray(Charsets.US_ASCII)
        val padding = ByteArray(totalBytes - png.size - PNG_CHUNK_OVERHEAD_BYTES)
        val checksum = CRC32()
        checksum.update(chunkType)
        checksum.update(padding)
        val output = ByteArrayOutputStream(totalBytes)
        DataOutputStream(output).use { data ->
            data.write(png, 0, endChunkStart)
            data.writeInt(padding.size)
            data.write(chunkType)
            data.write(padding)
            data.writeInt(checksum.value.toInt())
            data.write(png, endChunkStart, PNG_END_CHUNK_BYTES)
        }

        return output.toByteArray()
    }

    // 픽셀 데이터는 그대로 두고 헤더(IHDR)의 가로세로 값과 그 체크섬만 바꾼다.
    private fun pngDeclaring(
        width: Int,
        height: Int,
    ): ByteArray {
        val png = imageBytes("png")
        val header = ByteBuffer.wrap(png)
        header.putInt(16, width)
        header.putInt(20, height)
        val checksum = CRC32()
        checksum.update(png, 12, 17)
        header.putInt(29, checksum.value.toInt())

        return png
    }

    companion object {
        private const val PNG_END_CHUNK_BYTES = 12
        private const val PNG_CHUNK_OVERHEAD_BYTES = 12
    }
}
