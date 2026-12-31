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
import org.springframework.jdbc.core.JdbcTemplate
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
import proov.domain.s3.enums.ImageTargetType
import proov.domain.s3.policy.ImageUploadPolicy
import proov.domain.s3.scheduler.ImageCleanupScheduler
import proov.domain.s3.service.S3Service
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.global.exception.ErrorCode
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.URI
import java.nio.ByteBuffer
import java.time.Duration
import java.time.Instant
import java.util.HexFormat
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import javax.imageio.ImageIO

@ApplyExtension(SpringExtension::class)
@Import(AdjustableClockConfig::class, FakeS3Config::class)
@TestPropertySource(properties = ["proov.s3.bucket=proov-test-images", "proov.s3.cleanup-batch-size=2"])
class S3ControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val transaction: TransactionTemplate,
    @Autowired private val entityManager: EntityManager,
    @Autowired private val database: JdbcTemplate,
    @Autowired private val clock: AdjustableClock,
    @Autowired private val fakeS3: FakeS3Client,
    @Autowired private val s3Service: S3Service,
    @Autowired private val imageCleanupScheduler: ImageCleanupScheduler,
) : IntegrationSpec() {
    private val bucket = "proov-test-images"
    private val imagesPath = "/api/v1/s3/images"
    private val uploadUrlPath = "/api/v1/s3/images/upload-url"

    init {
        beforeEach {
            fakeS3.reset()
            clock.reset(Instant.parse("2026-12-12T03:00:00.750Z"))
        }

        context("POST /api/v1/s3/images") {
            test("JPEG를 원본 파일 이름과 무관한 회원별 키에 저장하고 업로드 완료 상태의 사진 ID와 형식, 크기를 반환한다") {
                val userId = createUser()
                val image = imageBytes("jpeg")
                val response = uploadImage(userId, MockMultipartFile("file", "..\\camera.JPEG", "image/jpeg", image))
                response.status shouldBe 201
                val uploaded = data(response)
                uploaded.properties().map { it.key }.toSet() shouldBe setOf("imageId", "contentType", "sizeBytes")

                val imageId = uploaded.path("imageId").asString()
                imageId shouldMatch Regex("[0-9A-Z]{13}")
                uploaded.path("contentType").asString() shouldBe "image/jpeg"
                uploaded.path("sizeBytes").asLong() shouldBe image.size.toLong()
                val stored = fakeS3.find(bucket, "images/$userId/$imageId.jpg")!!
                stored.contentType shouldBe "image/jpeg"
                stored.content.contentEquals(image) shouldBe true
                fakeS3.objectCount() shouldBe 1
                imageStatus(imageId) shouldBe "UPLOADED"
                database.queryForObject("select uploader_user_id from images where id = ?", String::class.java, imageId) shouldBe userId
            }

            test("PNG는 png 확장자의 키에 저장하고 요청마다 새 사진 ID를 만든다") {
                val userId = createUser()
                val file = MockMultipartFile("file", "image.png", "IMAGE/PNG", imageBytes("png"))

                val firstId = data(uploadImage(userId, file)).path("imageId").asString()
                val secondId = data(uploadImage(userId, file)).path("imageId").asString()

                firstId shouldNotBe secondId
                fakeS3.find(bucket, "images/$userId/$firstId.png")!!.contentType shouldBe "image/png"
                fakeS3.find(bucket, "images/$userId/$secondId.png") shouldNotBe null
            }

            test("허용하지 않는 형식이거나 확장자, 헤더, 실제 내용의 형식이 서로 다르면 415 IMAGE_TYPE_NOT_SUPPORTED로 거절한다") {
                val userId = createUser()
                val files = listOf(
                    MockMultipartFile("file", "image.gif", "image/gif", imageBytes("gif")),
                    MockMultipartFile("file", "image.png.exe", "image/png", imageBytes("png")),
                    MockMultipartFile("file", "image.jpg", "image/jpeg", imageBytes("png")),
                    MockMultipartFile("file", "image.png", "image/jpeg", imageBytes("png")),
                    MockMultipartFile("file", "image.jpg", "image/jpeg", "text".toByteArray()),
                    MockMultipartFile("file", "image.jpg", null, imageBytes("jpeg")),
                )
                for (file in files) {
                    val response = uploadImage(userId, file)
                    response.status shouldBe 415
                    code(response) shouldBe "IMAGE_TYPE_NOT_SUPPORTED"
                }
                fakeS3.objectCount() shouldBe 0
            }

            test("PNG로 선언한 JPEG와 HEIC 파일은 PNG 끝 청크가 없어도 손상이 아닌 415 IMAGE_TYPE_NOT_SUPPORTED로 거절한다") {
                val userId = createUser()
                val heic = HexFormat.of().parseHex("000000186674797068656963000000006d69663168656963")
                for (content in listOf(imageBytes("jpeg"), heic)) {
                    val response = uploadImage(userId, MockMultipartFile("file", "image.png", "image/png", content))
                    response.status shouldBe 415
                    code(response) shouldBe "IMAGE_TYPE_NOT_SUPPORTED"
                }
                fakeS3.objectCount() shouldBe 0
            }

            test("JPEG 끝 표시(FFD9) 뒤에 기기가 붙인 부가 데이터가 있어도 저장하고 그 안의 스캔 표시는 세지 않는다") {
                val userId = createUser()
                val trailer = ByteArray(1_000) { index -> if (index % 2 == 0) 0xFF.toByte() else 0xDA.toByte() }
                val image = imageBytes("jpeg", 64, 64) + trailer

                val response = uploadImage(userId, MockMultipartFile("file", "image.jpg", "image/jpeg", image))

                response.status shouldBe 201
                data(response).path("sizeBytes").asLong() shouldBe image.size.toLong()
            }

            test("스캔이 100개인 점진적 JPEG는 저장하고 100개를 넘으면 디코딩하지 않고 400 IMAGE_FILE_DAMAGED로 거절한다") {
                val userId = createUser()

                val accepted = uploadImage(userId, MockMultipartFile("file", "image.jpg", "image/jpeg", progressiveJpeg(100)))
                accepted.status shouldBe 201

                val rejected = uploadImage(userId, MockMultipartFile("file", "image.jpg", "image/jpeg", progressiveJpeg(101)))
                rejected.status shouldBe 400
                code(rejected) shouldBe "IMAGE_FILE_DAMAGED"
                fakeS3.objectCount() shouldBe 1
            }

            test("중간에 잘린 사진은 400 IMAGE_FILE_DAMAGED로, 빈 파일은 400 INVALID_INPUT으로 거절한다") {
                val userId = createUser()
                val png = imageBytes("png")
                val jpeg = imageBytes("jpeg", 64, 64)
                val damagedFiles = listOf(
                    MockMultipartFile("file", "image.png", "image/png", png.copyOf(png.size - 5)),
                    MockMultipartFile("file", "image.png", "image/png", png.copyOf(png.size / 2)),
                    MockMultipartFile("file", "image.jpg", "image/jpeg", jpeg.copyOf(jpeg.size / 2)),
                )
                for (file in damagedFiles) {
                    val response = uploadImage(userId, file)
                    response.status shouldBe 400
                    code(response) shouldBe "IMAGE_FILE_DAMAGED"
                }

                val empty = uploadImage(userId, MockMultipartFile("file", "image.png", "image/png", ByteArray(0)))
                empty.status shouldBe 400
                code(empty) shouldBe "INVALID_INPUT"
                fakeS3.objectCount() shouldBe 0
            }

            test("정확히 10,000,000바이트인 사진은 저장하고 1바이트라도 넘으면 413 IMAGE_SIZE_EXCEEDED로 거절한다") {
                val userId = createUser()
                ImageUploadPolicy.MAX_SIZE_BYTES shouldBe 10_000_000L
                val boundary = pngOfSize(10_000_000)

                val accepted = uploadImage(userId, MockMultipartFile("file", "image.png", "image/png", boundary))
                accepted.status shouldBe 201
                data(accepted).path("sizeBytes").asLong() shouldBe 10_000_000L

                val exceeded = uploadImage(userId, MockMultipartFile("file", "image.png", "image/png", boundary.copyOf(10_000_001)))
                exceeded.status shouldBe 413
                code(exceeded) shouldBe "IMAGE_SIZE_EXCEEDED"
                fakeS3.objectCount() shouldBe 1
            }

            test("한 변이나 전체 픽셀 수가 너무 큰 사진은 디코딩하지 않고 413 IMAGE_RESOLUTION_EXCEEDED로 거절한다") {
                val userId = createUser()
                for ((width, height) in listOf(10_000 to 10_000, 20_000 to 2)) {
                    val response = uploadImage(userId, MockMultipartFile("file", "image.png", "image/png", pngDeclaring(width, height)))
                    response.status shouldBe 413
                    code(response) shouldBe "IMAGE_RESOLUTION_EXCEEDED"
                }
                fakeS3.objectCount() shouldBe 0
            }

            test("한 변 16,384px, 전체 6,400만 픽셀인 사진까지 저장하고 1px이라도 넘으면 413 IMAGE_RESOLUTION_EXCEEDED로 거절한다") {
                val userId = createUser()
                for ((width, height) in listOf(16_384 to 1, 8_000 to 8_000)) {
                    val image = imageBytes("png", width, height, BufferedImage.TYPE_BYTE_BINARY)
                    val response = uploadImage(userId, MockMultipartFile("file", "image.png", "image/png", image))
                    response.status shouldBe 201
                }

                // 5,213 x 12,277은 6,400만보다 1픽셀 많다.
                for ((width, height) in listOf(16_385 to 1, 5_213 to 12_277)) {
                    val response = uploadImage(userId, MockMultipartFile("file", "image.png", "image/png", pngDeclaring(width, height)))
                    response.status shouldBe 413
                    code(response) shouldBe "IMAGE_RESOLUTION_EXCEEDED"
                }
                fakeS3.objectCount() shouldBe 2
            }

            test("사진을 두 장 보내거나 file이 아닌 이름으로 함께 보내면 저장하지 않고 400 INVALID_INPUT으로 거절한다") {
                val userId = createUser()
                val file = MockMultipartFile("file", "image.png", "image/png", imageBytes("png"))
                val extraFiles = listOf(file, MockMultipartFile("other", "extra.png", "image/png", imageBytes("png")))
                for (extraFile in extraFiles) {
                    val request = multipart(imagesPath).file(file).file(extraFile).with(jwt().jwt { it.subject(userId) })
                    val response = mockMvc.perform(request).andReturn().response
                    response.status shouldBe 400
                    code(response) shouldBe "INVALID_INPUT"
                }
                fakeS3.objectCount() shouldBe 0
            }

            test("S3 저장이 실패하면 503 IMAGE_STORAGE_UNAVAILABLE로 응답하고 대기 상태의 기록만 남겨 정리 작업에 맡긴다") {
                val userId = createUser()
                fakeS3.unavailable = true

                val response = uploadImage(userId, MockMultipartFile("file", "image.png", "image/png", imageBytes("png")))

                response.status shouldBe 503
                code(response) shouldBe "IMAGE_STORAGE_UNAVAILABLE"
                database.queryForList("select status from images", String::class.java) shouldBe listOf("PENDING")
            }

            test("검증에서 거절한 파일은 사진 기록을 만들지 않는다") {
                val userId = createUser()

                uploadImage(userId, MockMultipartFile("file", "image.jpg", "image/jpeg", "text".toByteArray())).status shouldBe 415
                imageCount() shouldBe 0L
            }

            test("로그인하지 않았거나 토큰의 회원이 없으면 401로 거절하고 저장하지 않는다") {
                val file = MockMultipartFile("file", "image.png", "image/png", imageBytes("png"))

                uploadImage(null, file).status shouldBe 401
                uploadImage("0000000000000", file).status shouldBe 401
                fakeS3.objectCount() shouldBe 0
            }

            test("API 문서의 multipart 요청은 사진 한 장을 담는 file 필드로 선언한다") {
                val response = mockMvc.perform(get("/v3/api-docs")).andReturn().response
                response.status shouldBe 200
                val upload = jsonMapper.readTree(response.contentAsByteArray).path("paths").path(imagesPath).path("post")
                val schema = upload.path("requestBody").path("content").path("multipart/form-data").path("schema")

                schema.path("properties").path("file").path("type").asString() shouldBe "string"
            }
        }

        context("POST /api/v1/s3/images/upload-url") {
            test("사진 ID와 S3에 직접 올릴 주소, 보내야 하는 헤더, 초 단위 만료 시각을 반환하고 대기 상태의 사진 기록을 남긴다") {
                val userId = createUser()
                val response = issueUploadUrl(userId, mapOf("contentType" to "image/jpeg", "contentLength" to 482_113))
                response.status shouldBe 201
                val issued = data(response)
                issued.properties().map { it.key }.toSet() shouldBe setOf("imageId", "uploadUrl", "uploadHeaders", "expiresAt")

                val imageId = issued.path("imageId").asString()
                imageId shouldMatch Regex("[0-9A-Z]{13}")
                val uploadUrl = URI.create(issued.path("uploadUrl").asString())
                uploadUrl.scheme shouldBe "https"
                uploadUrl.host shouldBe "proov-test-images.s3.ap-northeast-2.amazonaws.com"
                uploadUrl.path shouldBe "/images/$userId/$imageId.jpg"
                val signature = queryParameters(uploadUrl)
                signature["X-Amz-Expires"] shouldBe "600"
                // 덮어쓰기 방지 조건을 빼고 보내면 서명이 달라져야 한다.
                signature["X-Amz-SignedHeaders"] shouldBe "content-length;content-type;host;if-none-match"
                signature["X-Amz-Credential"]?.startsWith("test-access-key/") shouldBe true

                val uploadHeaders = issued.path("uploadHeaders")
                val headerNames = uploadHeaders.properties().map { it.key }.toSet()
                headerNames shouldBe setOf("Content-Type", "Content-Length", "If-None-Match")
                uploadHeaders.path("If-None-Match").asString() shouldBe "*"
                uploadHeaders.path("Content-Type").asString() shouldBe "image/jpeg"
                uploadHeaders.path("Content-Length").asString() shouldBe "482113"
                issued.path("expiresAt").asString() shouldBe "2026-12-12T03:10:00Z"
                fakeS3.objectCount() shouldBe 0
                imageStatus(imageId) shouldBe "PENDING"
                database.queryForObject("select issued_at from images where id = ?", Instant::class.java, imageId) shouldBe clock.instant()
            }

            test("형식이나 크기 때문에 거절한 요청은 사진 기록을 만들지 않는다") {
                val userId = createUser()

                issueUploadUrl(userId, mapOf("contentType" to "image/gif", "contentLength" to 1_000)).status shouldBe 415
                issueUploadUrl(userId, mapOf("contentType" to "image/png", "contentLength" to 10_000_001)).status shouldBe 413
                imageCount() shouldBe 0L
            }

            test("PNG는 대소문자와 관계없이 받고 확장자와 서명할 형식을 표준 값으로 맞춘다") {
                val userId = createUser()
                val issued = data(issueUploadUrl(userId, mapOf("contentType" to "IMAGE/PNG", "contentLength" to 1)))

                URI.create(issued.path("uploadUrl").asString()).path shouldBe "/images/$userId/${issued.path("imageId").asString()}.png"
                issued.path("uploadHeaders").path("Content-Type").asString() shouldBe "image/png"
            }

            test("같은 회원이 다시 요청하면 이전 사진을 덮어쓰지 않도록 새 사진 ID를 발급한다") {
                val userId = createUser()
                val request = mapOf("contentType" to "image/jpeg", "contentLength" to 1_000)

                val firstId = data(issueUploadUrl(userId, request)).path("imageId").asString()
                val secondId = data(issueUploadUrl(userId, request)).path("imageId").asString()

                firstId shouldNotBe secondId
            }

            test("요청 시각이 흐르면 만료 시각도 설정한 유효 시간만큼 뒤로 옮긴다") {
                val userId = createUser()
                clock.advance(Duration.ofSeconds(90))
                val issued = data(issueUploadUrl(userId, mapOf("contentType" to "image/png", "contentLength" to 1_000)))

                issued.path("expiresAt").asString() shouldBe "2026-12-12T03:11:30Z"
            }

            test("JPEG와 PNG가 아닌 형식은 415 IMAGE_TYPE_NOT_SUPPORTED로 거절한다") {
                val userId = createUser()
                for (contentType in listOf("image/gif", "image/webp", "image/heic", "image/jpg", "application/pdf", "image/jpeg; charset=binary")) {
                    val response = issueUploadUrl(userId, mapOf("contentType" to contentType, "contentLength" to 1_000))
                    response.status shouldBe 415
                    code(response) shouldBe "IMAGE_TYPE_NOT_SUPPORTED"
                }
            }

            test("정확히 10,000,000바이트까지 발급하고 1바이트라도 넘으면 413 IMAGE_SIZE_EXCEEDED로 거절한다") {
                val userId = createUser()
                val boundary = issueUploadUrl(userId, mapOf("contentType" to "image/jpeg", "contentLength" to 10_000_000))
                boundary.status shouldBe 201
                data(boundary).path("uploadHeaders").path("Content-Length").asString() shouldBe "10000000"

                val exceeded = issueUploadUrl(userId, mapOf("contentType" to "image/jpeg", "contentLength" to 10_000_001))
                exceeded.status shouldBe 413
                code(exceeded) shouldBe "IMAGE_SIZE_EXCEEDED"
            }

            test("형식과 크기가 모두 맞지 않으면 형식 오류를 먼저 안내한다") {
                val response = issueUploadUrl(createUser(), mapOf("contentType" to "video/mp4", "contentLength" to 10_000_001))

                code(response) shouldBe "IMAGE_TYPE_NOT_SUPPORTED"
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

        context("POST /api/v1/s3/images/{imageId}/complete") {
            test("앱이 올린 객체를 S3에서 확인하면 업로드 완료로 바꾸고, 같은 요청은 S3를 다시 부르지 않고 200으로 응답한다") {
                val userId = createUser()
                val imageId = issueImage(userId, 1_000)
                fakeS3.put(bucket, "images/$userId/$imageId.jpg", imageBytes("jpeg").copyOf(1_000), "image/jpeg")

                val response = completeUpload(userId, imageId)
                response.status shouldBe 200
                data(response).properties().map { it.key }.toSet() shouldBe setOf("imageId")
                data(response).path("imageId").asString() shouldBe imageId
                imageStatus(imageId) shouldBe "UPLOADED"

                fakeS3.unavailable = true
                val repeated = completeUpload(userId, imageId)
                repeated.status shouldBe 200
                data(repeated).path("imageId").asString() shouldBe imageId
            }

            test("S3에 객체가 아직 없으면 409 IMAGE_NOT_UPLOADED로 응답하고 업로드를 마친 뒤 다시 확인할 수 있다") {
                val userId = createUser()
                val imageId = issueImage(userId, 1_000)

                val response = completeUpload(userId, imageId)
                response.status shouldBe 409
                code(response) shouldBe "IMAGE_NOT_UPLOADED"
                imageStatus(imageId) shouldBe "PENDING"

                fakeS3.put(bucket, "images/$userId/$imageId.jpg", imageBytes("jpeg").copyOf(1_000), "image/jpeg")
                completeUpload(userId, imageId).status shouldBe 200
            }

            test("저장된 크기가 발급 때 선언한 크기와 다르면 400 IMAGE_UPLOAD_INVALID로 응답하고 그 사진은 다시 쓸 수 없다") {
                val userId = createUser()
                val imageId = issueImage(userId, 1_000)
                fakeS3.put(bucket, "images/$userId/$imageId.jpg", ByteArray(999), "image/jpeg")

                val response = completeUpload(userId, imageId)
                response.status shouldBe 400
                code(response) shouldBe "IMAGE_UPLOAD_INVALID"
                imageStatus(imageId) shouldBe "DISCARDED"

                val repeated = completeUpload(userId, imageId)
                repeated.status shouldBe 404
                code(repeated) shouldBe "IMAGE_NOT_FOUND"
            }

            test("같은 크기의 다른 형식과 손상된 파일은 검증 오류를 반환하고 정리 대상으로 남긴다") {
                val userId = createUser()
                val jpeg = imageBytes("jpeg", 64, 64)
                val invalidFiles = listOf(
                    imageBytes("png") to ErrorCode.IMAGE_TYPE_NOT_SUPPORTED,
                    ByteArray(512) to ErrorCode.IMAGE_TYPE_NOT_SUPPORTED,
                    jpeg.copyOf(jpeg.size / 2) to ErrorCode.IMAGE_FILE_DAMAGED,
                    progressiveJpeg(101) to ErrorCode.IMAGE_FILE_DAMAGED,
                )

                for ((bytes, expectedError) in invalidFiles) {
                    val imageId = issueImage(userId, bytes.size)
                    fakeS3.put(bucket, "images/$userId/$imageId.jpg", bytes, "image/jpeg")

                    val response = completeUpload(userId, imageId)
                    response.status shouldBe expectedError.status.value()
                    code(response) shouldBe expectedError.code
                    imageStatus(imageId) shouldBe "DISCARDED"
                    completeUpload(userId, imageId).status shouldBe 404
                }
            }

            test("파일과 MIME 형식이 같아도 발급한 객체 키의 확장자와 다르면 거절한다") {
                val userId = createUser()
                val png = imageBytes("png")
                val imageId = issueImage(userId, png.size)
                fakeS3.put(bucket, "images/$userId/$imageId.jpg", png, "image/png")

                val response = completeUpload(userId, imageId)

                response.status shouldBe 415
                code(response) shouldBe "IMAGE_TYPE_NOT_SUPPORTED"
                imageStatus(imageId) shouldBe "DISCARDED"
            }

            test("직접 올린 PNG도 10MB까지 허용하고 해상도 상한을 넘으면 정리 대상으로 남긴다") {
                val userId = createUser()
                val boundary = pngOfSize(10_000_000)
                val acceptedId = putDirectPng(userId, boundary)
                completeUpload(userId, acceptedId).status shouldBe 200
                imageStatus(acceptedId) shouldBe "UPLOADED"

                val rejectedId = putDirectPng(userId, pngDeclaring(16_385, 1))
                val response = completeUpload(userId, rejectedId)

                response.status shouldBe 413
                code(response) shouldBe "IMAGE_RESOLUTION_EXCEEDED"
                imageStatus(rejectedId) shouldBe "DISCARDED"
            }

            test("S3에서 읽다가 전송이 끊기면 503으로 응답하고 같은 사진을 다시 확인할 수 있다") {
                val userId = createUser()
                val imageId = putDirectPng(userId, imageBytes("png"))
                fakeS3.readContent = { content -> content.copyOf(content.size - 1) }

                val interrupted = completeUpload(userId, imageId)
                interrupted.status shouldBe 503
                code(interrupted) shouldBe "IMAGE_STORAGE_UNAVAILABLE"
                imageStatus(imageId) shouldBe "PENDING"

                fakeS3.readContent = null
                completeUpload(userId, imageId).status shouldBe 200
                imageStatus(imageId) shouldBe "UPLOADED"
            }

            test("같은 사진을 동시에 확인해도 두 요청이 모두 성공하고 완료 상태를 유지한다") {
                val userId = createUser()
                val imageId = putDirectPng(userId, imageBytes("png"))
                val bothReading = CyclicBarrier(2)
                fakeS3.readContent = { content ->
                    bothReading.await(10, TimeUnit.SECONDS)
                    content
                }
                val executor = Executors.newFixedThreadPool(2)
                try {
                    val requests = List(2) {
                        executor.submit(Callable { completeUpload(userId, imageId).status })
                    }

                    requests.map { it.get(15, TimeUnit.SECONDS) } shouldBe listOf(200, 200)
                    imageStatus(imageId) shouldBe "UPLOADED"
                } finally {
                    executor.shutdownNow()
                }
            }

            test("다른 회원의 사진과 없는 사진은 같은 404 IMAGE_NOT_FOUND로 응답하고 로그인이 없으면 401이다") {
                val userId = createUser()
                val otherUserId = createUser("other-user")
                val imageId = issueImage(userId, 1_000)
                fakeS3.put(bucket, "images/$userId/$imageId.jpg", imageBytes("jpeg").copyOf(1_000), "image/jpeg")

                for (response in listOf(completeUpload(otherUserId, imageId), completeUpload(userId, "not-tsid"), completeUpload(userId, "0000000000000"))) {
                    response.status shouldBe 404
                    code(response) shouldBe "IMAGE_NOT_FOUND"
                }
                completeUpload(null, imageId).status shouldBe 401
                completeUpload("0000000000000", imageId).status shouldBe 401
                imageStatus(imageId) shouldBe "PENDING"
            }

            test("발급 후 24시간이 되기 직전까지 확인할 수 있고 24시간이 되면 404 IMAGE_NOT_FOUND로 응답한다") {
                val userId = createUser()
                val firstId = issueImage(userId, 1_000)
                val secondId = issueImage(userId, 1_000)
                fakeS3.put(bucket, "images/$userId/$firstId.jpg", imageBytes("jpeg").copyOf(1_000), "image/jpeg")
                fakeS3.put(bucket, "images/$userId/$secondId.jpg", imageBytes("jpeg").copyOf(1_000), "image/jpeg")

                clock.advance(Duration.ofHours(24).minusNanos(1_000))
                completeUpload(userId, firstId).status shouldBe 200

                clock.advance(Duration.ofNanos(1_000))
                val expired = completeUpload(userId, secondId)
                expired.status shouldBe 404
                code(expired) shouldBe "IMAGE_NOT_FOUND"
            }

            test("S3 확인이 실패하면 503 IMAGE_STORAGE_UNAVAILABLE로 응답하고 상태를 바꾸지 않는다") {
                val userId = createUser()
                val imageId = issueImage(userId, 1_000)
                fakeS3.unavailable = true

                val response = completeUpload(userId, imageId)

                response.status shouldBe 503
                code(response) shouldBe "IMAGE_STORAGE_UNAVAILABLE"
                imageStatus(imageId) shouldBe "PENDING"
            }

            test("서버로 직접 올린 사진은 이미 완료 상태라 확인 요청도 200으로 응답한다") {
                val userId = createUser()
                val imageId = uploadPng(userId)

                completeUpload(userId, imageId).status shouldBe 200
            }
        }

        context("쓰이지 않는 사진 정리") {
            test("발급 후 24시간이 지난 미첨부 사진만 S3 객체와 기록을 지우고 그 직전에는 남겨 둔다") {
                val userId = createUser()
                issueImage(userId, 1_000)
                uploadPng(userId)

                clock.advance(Duration.ofHours(24).minusNanos(1_000))
                imageCleanupScheduler.deleteDiscardedImages()
                imageCount() shouldBe 2L
                fakeS3.objectCount() shouldBe 1

                clock.advance(Duration.ofNanos(1_000))
                imageCleanupScheduler.deleteDiscardedImages()
                imageCount() shouldBe 0L
                fakeS3.objectCount() shouldBe 0
            }

            test("대상에 연결된 사진은 기한이 지나도 남기고 분리된 사진은 업로드 주소가 만료되면 24시간 기한 전에도 지운다") {
                val userId = createUser()
                val attachedId = uploadPng(userId)
                val detachedId = uploadPng(userId)
                transaction.executeWithoutResult {
                    s3Service.attachImage(userId, attachedId, ImageTargetType.PROFILE, userId)
                    s3Service.attachImage(userId, detachedId, ImageTargetType.VERIFICATION, "0000000000001")
                }
                transaction.executeWithoutResult {
                    s3Service.detachAllImages(ImageTargetType.VERIFICATION, "0000000000001")
                }

                clock.advance(Duration.ofMinutes(10))
                imageCleanupScheduler.deleteDiscardedImages()
                database.queryForList("select id from images", String::class.java) shouldBe listOf(attachedId)
                fakeS3.find(bucket, "images/$userId/$detachedId.png") shouldBe null

                clock.advance(Duration.ofDays(30))
                imageCleanupScheduler.deleteDiscardedImages()
                imageStatus(attachedId) shouldBe "UPLOADED"
                fakeS3.find(bucket, "images/$userId/$attachedId.png") shouldNotBe null
            }

            test("정리 대상이어도 업로드 주소가 만료되기 전에는 지우지 않아 같은 주소로 다시 올린 객체가 기록 없이 남지 않는다") {
                val userId = createUser()
                val imageId = issueImage(userId, 1_000)
                fakeS3.put(bucket, "images/$userId/$imageId.jpg", ByteArray(999), "image/jpeg")
                completeUpload(userId, imageId).status shouldBe 400
                imageStatus(imageId) shouldBe "DISCARDED"

                clock.advance(Duration.ofMinutes(10).minusNanos(1_000))
                imageCleanupScheduler.deleteDiscardedImages()
                imageStatus(imageId) shouldBe "DISCARDED"
                fakeS3.objectCount() shouldBe 1

                clock.advance(Duration.ofNanos(1_000))
                imageCleanupScheduler.deleteDiscardedImages()
                imageCount() shouldBe 0L
                fakeS3.objectCount() shouldBe 0
            }

            test("S3 삭제가 실패하면 기록을 남겨 두었다가 다음 주기에 다시 지운다") {
                val userId = createUser()
                val imageId = uploadPng(userId)
                clock.advance(Duration.ofHours(24))
                fakeS3.unavailable = true

                imageCleanupScheduler.deleteDiscardedImages()
                imageStatus(imageId) shouldBe "DISCARDED"
                fakeS3.objectCount() shouldBe 1

                fakeS3.unavailable = false
                imageCleanupScheduler.deleteDiscardedImages()
                imageCount() shouldBe 0L
                fakeS3.objectCount() shouldBe 0
            }

            test("미첨부 기한이 지나도 한 트랜잭션에서는 설정한 두 건만 정리 대상으로 바꾼다") {
                val userId = createUser()
                val imageIds = List(5) { uploadPng(userId) }
                clock.advance(Duration.ofHours(24))

                val batch = s3Service.discardExpiredImages(clock.instant(), afterId = null)

                batch.size shouldBe 2
                imageIds.count { imageStatus(it) == "DISCARDED" } shouldBe 2
                imageIds.count { imageStatus(it) == "UPLOADED" } shouldBe 3
            }

            test("첫 배치의 모든 키가 삭제 거절돼도 다음 배치를 지우고 실패한 키만 다음 실행에 다시 처리한다") {
                val userId = createUser()
                val imageIds = List(4) { uploadPng(userId) }.sorted()
                clock.advance(Duration.ofHours(24))
                fakeS3.blockedDeleteKeys = imageIds.take(2).map { "images/$userId/$it.png" }.toSet()

                imageCleanupScheduler.deleteDiscardedImages()

                imageCount() shouldBe 2L
                fakeS3.objectCount() shouldBe 2
                imageIds.take(2).forEach { imageStatus(it) shouldBe "DISCARDED" }

                fakeS3.blockedDeleteKeys = emptySet()
                imageCleanupScheduler.deleteDiscardedImages()
                imageCount() shouldBe 0L
                fakeS3.objectCount() shouldBe 0
            }

            test("설정한 개수씩 나눠 지우고 배치가 가득 차면 같은 주기에 다음 배치를 이어서 지운다") {
                val userId = createUser()
                repeat(5) { uploadPng(userId) }
                clock.advance(Duration.ofHours(24))

                imageCleanupScheduler.deleteDiscardedImages()
                imageCount() shouldBe 0L
                fakeS3.objectCount() shouldBe 0
            }
        }
    }

    private fun issueImage(
        userId: String,
        contentLength: Int,
    ): String {
        val response = issueUploadUrl(userId, mapOf("contentType" to "image/jpeg", "contentLength" to contentLength))
        response.status shouldBe 201

        return data(response).path("imageId").asString()
    }

    // 서명한 크기와 형식대로 앱이 PUT을 마친 상태를 만든다.
    private fun putDirectPng(
        userId: String,
        bytes: ByteArray,
    ): String {
        val request = mapOf("contentType" to "image/png", "contentLength" to bytes.size)
        val imageId = data(issueUploadUrl(userId, request)).path("imageId").asString()
        fakeS3.put(bucket, "images/$userId/$imageId.png", bytes, "image/png")

        return imageId
    }

    private fun uploadPng(
        userId: String,
    ): String {
        val response = uploadImage(userId, MockMultipartFile("file", "image.png", "image/png", imageBytes("png")))
        response.status shouldBe 201

        return data(response).path("imageId").asString()
    }

    private fun completeUpload(
        userId: String?,
        imageId: String,
    ): MockHttpServletResponse {
        val builder = post("$imagesPath/$imageId/complete")
        if (userId != null) {
            builder.with(jwt().jwt { it.subject(userId) })
        }

        return mockMvc.perform(builder).andReturn().response
    }

    private fun imageStatus(
        imageId: String,
    ): String? {
        return database.queryForObject("select status from images where id = ?", String::class.java, imageId)
    }

    private fun imageCount(): Long {
        return database.queryForObject("select count(*) from images", Long::class.java)!!
    }

    private fun uploadImage(
        userId: String?,
        file: MockMultipartFile,
    ): MockHttpServletResponse {
        val builder = multipart(imagesPath).file(file)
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

    private fun createUser(
        name: String = "image-user",
    ): String {
        return transaction.execute {
            val user = User.create(SocialProvider.KAKAO, name, name)
            entityManager.persist(user)

            user.id
        }
    }

    // 해상도가 큰 사진은 픽셀당 1비트인 흑백 형식(TYPE_BYTE_BINARY)으로 만들어 테스트 메모리와 파일 크기를 줄인다.
    private fun imageBytes(
        format: String,
        width: Int = 5,
        height: Int = 4,
        imageType: Int = BufferedImage.TYPE_INT_RGB,
    ): ByteArray {
        val output = ByteArrayOutputStream()
        ImageIO.write(BufferedImage(width, height, imageType), format, output)

        return output.toByteArray()
    }

    // 8x8 흑백 점진적 JPEG를 직접 만든다. 디코더가 경고 없이 읽는 DC 첫 스캔을 반복해 스캔 수만 늘린다.
    private fun progressiveJpeg(
        scanCount: Int,
    ): ByteArray {
        val hex = HexFormat.of()
        val output = ByteArrayOutputStream()
        output.write(hex.parseHex(JPEG_PROGRESSIVE_HEADER))
        repeat(scanCount) {
            output.write(hex.parseHex(JPEG_DC_SCAN))
        }
        output.write(hex.parseHex(JPEG_END_OF_IMAGE))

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

        // SOI, 모든 값이 1인 양자화 표(DQT), 8x8 한 성분의 점진적 프레임(SOF2), 0 차이 하나만 가진 DC 허프만 표(DHT)다.
        private val JPEG_PROGRESSIVE_HEADER = "ffd8" +
            "ffdb004300" + "01".repeat(64) +
            "ffc2000b080008000801011100" +
            "ffc4001400" + "01" + "00".repeat(15) + "00"

        // DC 첫 스캔(SOS, Ss=Se=Ah=Al=0)과 차이 0을 뜻하는 1비트 0에 채움 비트 1을 붙인 압축 데이터 한 바이트다.
        private const val JPEG_DC_SCAN = "ffda0008010100000000" + "7f"
        private const val JPEG_END_OF_IMAGE = "ffd9"
    }
}
