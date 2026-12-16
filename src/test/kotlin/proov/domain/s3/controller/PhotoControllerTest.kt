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
import proov.domain.s3.enums.PhotoTargetType
import proov.domain.s3.policy.PhotoUploadPolicy
import proov.domain.s3.scheduler.PhotoCleanupScheduler
import proov.domain.s3.service.PhotoAttachmentService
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
@TestPropertySource(properties = ["proov.s3.bucket=proov-test-photos", "proov.s3.cleanup-batch-size=2"])
class PhotoControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val transaction: TransactionTemplate,
    @Autowired private val entityManager: EntityManager,
    @Autowired private val database: JdbcTemplate,
    @Autowired private val clock: AdjustableClock,
    @Autowired private val fakeS3: FakeS3Client,
    @Autowired private val photoAttachmentService: PhotoAttachmentService,
    @Autowired private val photoCleanupScheduler: PhotoCleanupScheduler,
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
            test("JPEG를 원본 파일 이름과 무관한 회원별 키에 저장하고 업로드 완료 상태의 사진 ID와 형식, 크기를 반환한다") {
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
                photoStatus(photoId) shouldBe "UPLOADED"
                database.queryForObject("select uploader_user_id from stored_photos where id = ?", String::class.java, photoId) shouldBe userId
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

            test("S3 저장이 실패하면 503 PHOTO_STORAGE_UNAVAILABLE로 응답하고 대기 상태의 기록만 남겨 정리 작업에 맡긴다") {
                val userId = createUser()
                fakeS3.unavailable = true

                val response = uploadPhoto(userId, MockMultipartFile("file", "photo.png", "image/png", imageBytes("png")))

                response.status shouldBe 503
                code(response) shouldBe "PHOTO_STORAGE_UNAVAILABLE"
                database.queryForList("select status from stored_photos", String::class.java) shouldBe listOf("PENDING")
            }

            test("검증에서 거절한 파일은 사진 기록을 만들지 않는다") {
                val userId = createUser()

                uploadPhoto(userId, MockMultipartFile("file", "photo.jpg", "image/jpeg", "text".toByteArray())).status shouldBe 415
                photoCount() shouldBe 0L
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
            test("사진 ID와 S3에 직접 올릴 주소, 보내야 하는 헤더, 초 단위 만료 시각을 반환하고 대기 상태의 사진 기록을 남긴다") {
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
                photoStatus(photoId) shouldBe "PENDING"
                database.queryForObject("select issued_at from stored_photos where id = ?", Instant::class.java, photoId) shouldBe clock.instant()
            }

            test("형식이나 크기 때문에 거절한 요청은 사진 기록을 만들지 않는다") {
                val userId = createUser()

                issueUploadUrl(userId, mapOf("contentType" to "image/gif", "contentLength" to 1_000)).status shouldBe 415
                issueUploadUrl(userId, mapOf("contentType" to "image/png", "contentLength" to 10_000_001)).status shouldBe 413
                photoCount() shouldBe 0L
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

        context("POST /api/v1/s3/photos/{photoId}/complete") {
            test("앱이 올린 객체를 S3에서 확인하면 업로드 완료로 바꾸고, 같은 요청은 S3를 다시 부르지 않고 200으로 응답한다") {
                val userId = createUser()
                val photoId = issuePhoto(userId, 1_000)
                fakeS3.put(bucket, "photos/$userId/$photoId.jpg", ByteArray(1_000), "image/jpeg")

                val response = completeUpload(userId, photoId)
                response.status shouldBe 200
                data(response).properties().map { it.key }.toSet() shouldBe setOf("photoId")
                data(response).path("photoId").asString() shouldBe photoId
                photoStatus(photoId) shouldBe "UPLOADED"

                fakeS3.unavailable = true
                val repeated = completeUpload(userId, photoId)
                repeated.status shouldBe 200
                data(repeated).path("photoId").asString() shouldBe photoId
            }

            test("S3에 객체가 아직 없으면 409 PHOTO_NOT_UPLOADED로 응답하고 업로드를 마친 뒤 다시 확인할 수 있다") {
                val userId = createUser()
                val photoId = issuePhoto(userId, 1_000)

                val response = completeUpload(userId, photoId)
                response.status shouldBe 409
                code(response) shouldBe "PHOTO_NOT_UPLOADED"
                photoStatus(photoId) shouldBe "PENDING"

                fakeS3.put(bucket, "photos/$userId/$photoId.jpg", ByteArray(1_000), "image/jpeg")
                completeUpload(userId, photoId).status shouldBe 200
            }

            test("저장된 크기가 발급 때 선언한 크기와 다르면 400 PHOTO_UPLOAD_INVALID로 응답하고 그 사진은 다시 쓸 수 없다") {
                val userId = createUser()
                val photoId = issuePhoto(userId, 1_000)
                fakeS3.put(bucket, "photos/$userId/$photoId.jpg", ByteArray(999), "image/jpeg")

                val response = completeUpload(userId, photoId)
                response.status shouldBe 400
                code(response) shouldBe "PHOTO_UPLOAD_INVALID"
                photoStatus(photoId) shouldBe "DISCARDED"

                val repeated = completeUpload(userId, photoId)
                repeated.status shouldBe 404
                code(repeated) shouldBe "PHOTO_NOT_FOUND"
            }

            test("다른 회원의 사진과 없는 사진은 같은 404 PHOTO_NOT_FOUND로 응답하고 로그인이 없으면 401이다") {
                val userId = createUser()
                val otherUserId = createUser("other-user")
                val photoId = issuePhoto(userId, 1_000)
                fakeS3.put(bucket, "photos/$userId/$photoId.jpg", ByteArray(1_000), "image/jpeg")

                for (response in listOf(completeUpload(otherUserId, photoId), completeUpload(userId, "not-tsid"), completeUpload(userId, "0000000000000"))) {
                    response.status shouldBe 404
                    code(response) shouldBe "PHOTO_NOT_FOUND"
                }
                completeUpload(null, photoId).status shouldBe 401
                completeUpload("0000000000000", photoId).status shouldBe 401
                photoStatus(photoId) shouldBe "PENDING"
            }

            test("발급 후 24시간이 되기 직전까지 확인할 수 있고 24시간이 되면 404 PHOTO_NOT_FOUND로 응답한다") {
                val userId = createUser()
                val firstId = issuePhoto(userId, 1_000)
                val secondId = issuePhoto(userId, 1_000)
                fakeS3.put(bucket, "photos/$userId/$firstId.jpg", ByteArray(1_000), "image/jpeg")
                fakeS3.put(bucket, "photos/$userId/$secondId.jpg", ByteArray(1_000), "image/jpeg")

                clock.advance(Duration.ofHours(24).minusNanos(1_000))
                completeUpload(userId, firstId).status shouldBe 200

                clock.advance(Duration.ofNanos(1_000))
                val expired = completeUpload(userId, secondId)
                expired.status shouldBe 404
                code(expired) shouldBe "PHOTO_NOT_FOUND"
            }

            test("S3 확인이 실패하면 503 PHOTO_STORAGE_UNAVAILABLE로 응답하고 상태를 바꾸지 않는다") {
                val userId = createUser()
                val photoId = issuePhoto(userId, 1_000)
                fakeS3.unavailable = true

                val response = completeUpload(userId, photoId)

                response.status shouldBe 503
                code(response) shouldBe "PHOTO_STORAGE_UNAVAILABLE"
                photoStatus(photoId) shouldBe "PENDING"
            }

            test("서버로 직접 올린 사진은 이미 완료 상태라 확인 요청도 200으로 응답한다") {
                val userId = createUser()
                val photoId = uploadPng(userId)

                completeUpload(userId, photoId).status shouldBe 200
            }
        }

        context("쓰이지 않는 사진 정리") {
            test("발급 후 24시간이 지난 미첨부 사진만 S3 객체와 기록을 지우고 그 직전에는 남겨 둔다") {
                val userId = createUser()
                issuePhoto(userId, 1_000)
                uploadPng(userId)

                clock.advance(Duration.ofHours(24).minusNanos(1_000))
                photoCleanupScheduler.deleteDiscardedPhotos()
                photoCount() shouldBe 2L
                fakeS3.objectCount() shouldBe 1

                clock.advance(Duration.ofNanos(1_000))
                photoCleanupScheduler.deleteDiscardedPhotos()
                photoCount() shouldBe 0L
                fakeS3.objectCount() shouldBe 0
            }

            test("대상에 연결된 사진은 기한이 지나도 남기고 분리된 사진은 기한 전에도 지운다") {
                val userId = createUser()
                val attachedId = uploadPng(userId)
                val detachedId = uploadPng(userId)
                transaction.executeWithoutResult {
                    photoAttachmentService.attach(userId, attachedId, PhotoTargetType.PROFILE, userId)
                    photoAttachmentService.attach(userId, detachedId, PhotoTargetType.VERIFICATION, "0000000000001")
                }
                transaction.executeWithoutResult { photoAttachmentService.detachAll(PhotoTargetType.VERIFICATION, "0000000000001") }

                photoCleanupScheduler.deleteDiscardedPhotos()
                database.queryForList("select id from stored_photos", String::class.java) shouldBe listOf(attachedId)
                fakeS3.find(bucket, "photos/$userId/$detachedId.png") shouldBe null

                clock.advance(Duration.ofDays(30))
                photoCleanupScheduler.deleteDiscardedPhotos()
                photoStatus(attachedId) shouldBe "UPLOADED"
                fakeS3.find(bucket, "photos/$userId/$attachedId.png") shouldNotBe null
            }

            test("S3 삭제가 실패하면 기록을 남겨 두었다가 다음 주기에 다시 지운다") {
                val userId = createUser()
                val photoId = uploadPng(userId)
                clock.advance(Duration.ofHours(24))
                fakeS3.unavailable = true

                photoCleanupScheduler.deleteDiscardedPhotos()
                photoStatus(photoId) shouldBe "DISCARDED"
                fakeS3.objectCount() shouldBe 1

                fakeS3.unavailable = false
                photoCleanupScheduler.deleteDiscardedPhotos()
                photoCount() shouldBe 0L
                fakeS3.objectCount() shouldBe 0
            }

            test("한 번에 설정한 개수만 지우고 남은 사진은 다음 주기에 지운다") {
                val userId = createUser()
                repeat(3) { uploadPng(userId) }
                clock.advance(Duration.ofHours(24))

                photoCleanupScheduler.deleteDiscardedPhotos()
                photoCount() shouldBe 1L
                fakeS3.objectCount() shouldBe 1

                photoCleanupScheduler.deleteDiscardedPhotos()
                photoCount() shouldBe 0L
                fakeS3.objectCount() shouldBe 0
            }
        }
    }

    private fun issuePhoto(
        userId: String,
        contentLength: Int,
    ): String {
        val response = issueUploadUrl(userId, mapOf("contentType" to "image/jpeg", "contentLength" to contentLength))
        response.status shouldBe 201

        return data(response).path("photoId").asString()
    }

    private fun uploadPng(
        userId: String,
    ): String {
        val response = uploadPhoto(userId, MockMultipartFile("file", "photo.png", "image/png", imageBytes("png")))
        response.status shouldBe 201

        return data(response).path("photoId").asString()
    }

    private fun completeUpload(
        userId: String?,
        photoId: String,
    ): MockHttpServletResponse {
        val builder = post("$photosPath/$photoId/complete")
        if (userId != null) {
            builder.with(jwt().jwt { it.subject(userId) })
        }

        return mockMvc.perform(builder).andReturn().response
    }

    private fun photoStatus(
        photoId: String,
    ): String? {
        return database.queryForObject("select status from stored_photos where id = ?", String::class.java, photoId)
    }

    private fun photoCount(): Long {
        return database.queryForObject("select count(*) from stored_photos", Long::class.java)!!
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

    private fun createUser(
        name: String = "photo-user",
    ): String {
        return transaction.execute {
            val user = User.create(SocialProvider.KAKAO, name, name)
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
