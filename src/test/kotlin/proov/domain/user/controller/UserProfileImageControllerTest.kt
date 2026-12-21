package proov.domain.user.controller

import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.transaction.support.TransactionTemplate
import proov.common.IntegrationSpec
import proov.config.AdjustableClock
import proov.config.AdjustableClockConfig
import proov.config.FakeS3Config
import proov.domain.s3.entity.Image
import proov.domain.s3.enums.ImageContentType
import proov.domain.s3.enums.ImageTargetType
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// 프로필 사진은 사진 저장소 대역과 버킷 설정이 필요해 닉네임만 다루는 UserControllerTest와 구성을 나눈다.
@ApplyExtension(SpringExtension::class)
@Import(AdjustableClockConfig::class, FakeS3Config::class)
@TestPropertySource(properties = ["proov.s3.bucket=proov-test-images"])
class UserProfileImageControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val transaction: TransactionTemplate,
    @Autowired private val entityManager: EntityManager,
    @Autowired private val database: JdbcTemplate,
    @Autowired private val clock: AdjustableClock,
) : IntegrationSpec() {
    private val path = "/api/v1/users/me"
    private var fixtureSequence = 0

    init {
        beforeEach {
            fixtureSequence = 0
            clock.reset(Instant.parse("2026-12-12T03:00:00Z"))
        }

        context("GET /api/v1/users/me") {
            test("프로필 사진을 설정하지 않았으면 profileImage를 null로 반환한다") {
                val userId = createUser()

                val profile = data(call(HttpMethod.GET, userId))

                profile.properties().map { it.key }.toSet() shouldBe setOf("id", "nickname", "profileImage")
                profile.path("id").asString() shouldBe userId
                profile.path("profileImage").isNull shouldBe true
            }

            test("내 프로필 사진의 ID와 조회 주소를 반환하고 다른 회원의 사진은 섞지 않는다") {
                val userId = createUser()
                val otherUserId = createUser()
                val imageId = createImage(userId)
                val otherImageId = createImage(otherUserId)
                call(HttpMethod.PATCH, userId, mapOf("imageId" to imageId)).status shouldBe 200
                call(HttpMethod.PATCH, otherUserId, mapOf("imageId" to otherImageId)).status shouldBe 200

                val profileImage = data(call(HttpMethod.GET, userId)).path("profileImage")

                profileImage.properties().map { it.key }.toSet() shouldBe setOf("imageId", "url")
                profileImage.path("imageId").asString() shouldBe imageId
                URI.create(profileImage.path("url").asString()).path shouldBe "/images/$userId/$imageId.jpg"
                data(call(HttpMethod.GET, otherUserId)).path("profileImage").path("imageId").asString() shouldBe otherImageId
            }
        }

        context("PATCH /api/v1/users/me") {
            test("사진만 보내면 닉네임은 그대로 두고 프로필 사진을 연결해 변경 뒤 프로필을 반환한다") {
                val userId = createUser()
                val nickname = nicknameOf(userId)
                val imageId = createImage(userId)

                val response = call(HttpMethod.PATCH, userId, mapOf("imageId" to imageId))

                response.status shouldBe 200
                data(response).path("nickname").asString() shouldBe nickname
                data(response).path("profileImage").path("imageId").asString() shouldBe imageId
                targetOf(imageId) shouldBe "PROFILE:$userId"
            }

            test("닉네임과 사진을 함께 보내면 한 번에 바꾼다") {
                val userId = createUser()
                val imageId = createImage(userId)

                val response = call(HttpMethod.PATCH, userId, mapOf("nickname" to "  새   이름 ", "imageId" to imageId))

                response.status shouldBe 200
                data(response).path("nickname").asString() shouldBe "새 이름"
                data(response).path("profileImage").path("imageId").asString() shouldBe imageId
                data(call(HttpMethod.GET, userId)).path("nickname").asString() shouldBe "새 이름"
            }

            test("닉네임만 보내면 프로필 사진은 그대로 둔다") {
                val userId = createUser()
                val imageId = createImage(userId)
                call(HttpMethod.PATCH, userId, mapOf("imageId" to imageId)).status shouldBe 200

                val response = call(HttpMethod.PATCH, userId, mapOf("nickname" to "새 이름"))

                response.status shouldBe 200
                data(response).path("nickname").asString() shouldBe "새 이름"
                data(response).path("profileImage").path("imageId").asString() shouldBe imageId
            }

            test("새 사진으로 바꾸면 이전 사진은 정리 대상이 되고 같은 사진을 다시 보내도 성공한다") {
                val userId = createUser()
                val previousImageId = createImage(userId)
                val newImageId = createImage(userId)
                call(HttpMethod.PATCH, userId, mapOf("imageId" to previousImageId)).status shouldBe 200

                call(HttpMethod.PATCH, userId, mapOf("imageId" to newImageId)).status shouldBe 200
                val response = call(HttpMethod.PATCH, userId, mapOf("imageId" to newImageId))

                response.status shouldBe 200
                data(response).path("profileImage").path("imageId").asString() shouldBe newImageId
                statusOf(previousImageId) shouldBe "DISCARDED"
                statusOf(newImageId) shouldBe "UPLOADED"
            }

            test("resetImage가 true면 기본 이미지로 되돌리고 사진이 없는 회원이 다시 요청해도 성공한다") {
                val userId = createUser()
                val imageId = createImage(userId)
                call(HttpMethod.PATCH, userId, mapOf("imageId" to imageId)).status shouldBe 200

                val response = call(HttpMethod.PATCH, userId, mapOf("resetImage" to true))

                response.status shouldBe 200
                data(response).path("profileImage").isNull shouldBe true
                statusOf(imageId) shouldBe "DISCARDED"
                call(HttpMethod.PATCH, userId, mapOf("resetImage" to true)).status shouldBe 200
                data(call(HttpMethod.GET, userId)).path("profileImage").isNull shouldBe true
            }

            test("사진 교체와 기본 이미지 복귀를 함께 보내거나 바꿀 항목이 없으면 400으로 거절한다") {
                val userId = createUser()
                val imageId = createImage(userId)
                val invalidBodies = listOf(
                    mapOf("imageId" to imageId, "resetImage" to true),
                    emptyMap<String, Any>(),
                    mapOf("resetImage" to false),
                    mapOf("nickname" to null, "imageId" to null),
                )

                for (body in invalidBodies) {
                    val response = call(HttpMethod.PATCH, userId, body)
                    response.status shouldBe 400
                    code(response) shouldBe "INVALID_INPUT"
                }
                targetOf(imageId) shouldBe null
            }

            test("쓸 수 없는 사진이면 사진 서비스의 오류로 거절하고 함께 보낸 닉네임도 바꾸지 않는다") {
                val userId = createUser()
                val otherUserId = createUser()
                val nickname = nicknameOf(userId)
                val otherUserImageId = createImage(otherUserId)
                val pendingImageId = createImage(userId, uploaded = false)
                val attachedImageId = createImage(userId)
                transaction.executeWithoutResult {
                    entityManager.find(Image::class.java, attachedImageId).attachTo(ImageTargetType.VERIFICATION, "0000000000011")
                }
                val rejections = linkedMapOf(
                    "not-tsid" to "IMAGE_NOT_FOUND",
                    otherUserImageId to "IMAGE_NOT_FOUND",
                    pendingImageId to "IMAGE_NOT_UPLOADED",
                    attachedImageId to "IMAGE_ALREADY_ATTACHED",
                )

                rejections.forEach { (imageId, errorCode) ->
                    code(call(HttpMethod.PATCH, userId, mapOf("nickname" to "바뀌면 안 됨", "imageId" to imageId))) shouldBe errorCode
                }
                nicknameOf(userId) shouldBe nickname
                data(call(HttpMethod.GET, userId)).path("profileImage").isNull shouldBe true
                targetOf(otherUserImageId) shouldBe null
            }

            test("닉네임이 중복이면 함께 보낸 사진도 연결하지 않고 기존 프로필 사진을 유지한다") {
                val userId = createUser()
                val otherUserId = createUser()
                val currentImageId = createImage(userId)
                val newImageId = createImage(userId)
                call(HttpMethod.PATCH, userId, mapOf("imageId" to currentImageId)).status shouldBe 200

                val response = call(HttpMethod.PATCH, userId, mapOf("nickname" to nicknameOf(otherUserId), "imageId" to newImageId))

                response.status shouldBe 409
                code(response) shouldBe "NICKNAME_TAKEN"
                targetOf(newImageId) shouldBe null
                statusOf(currentImageId) shouldBe "UPLOADED"
                data(call(HttpMethod.GET, userId)).path("profileImage").path("imageId").asString() shouldBe currentImageId
            }

            test("같은 회원이 서로 다른 사진으로 동시에 바꿔도 프로필 사진은 한 장만 남는다") {
                val userId = createUser()
                val imageIds = listOf(createImage(userId), createImage(userId))
                val executor = Executors.newFixedThreadPool(2)
                val start = CountDownLatch(1)
                try {
                    val responses = imageIds.map { imageId ->
                        executor.submit(Callable {
                            start.await(5, TimeUnit.SECONDS)
                            call(HttpMethod.PATCH, userId, mapOf("imageId" to imageId))
                        })
                    }
                    start.countDown()

                    responses.map { it.get(15, TimeUnit.SECONDS).status } shouldBe listOf(200, 200)
                    imageIds.map { statusOf(it) }.toSet() shouldBe setOf("DISCARDED", "UPLOADED")
                    val profileImageId = data(call(HttpMethod.GET, userId)).path("profileImage").path("imageId").asString()
                    statusOf(profileImageId) shouldBe "UPLOADED"
                } finally {
                    executor.shutdownNow()
                }
            }

            test("로그인하지 않았거나 토큰의 회원이 없으면 401로 응답하고 사진을 연결하지 않는다") {
                val userId = createUser()
                val imageId = createImage(userId)

                call(HttpMethod.PATCH, null, mapOf("imageId" to imageId)).status shouldBe 401
                call(HttpMethod.PATCH, "missing-user", mapOf("imageId" to imageId)).status shouldBe 401
                call(HttpMethod.GET, "missing-user").status shouldBe 401
                targetOf(imageId) shouldBe null
            }
        }
    }

    private fun call(
        method: HttpMethod,
        userId: String?,
        body: Any? = null,
    ): MockHttpServletResponse {
        val builder = request(method, path)
        if (userId != null) {
            builder.with(jwt().jwt { it.subject(userId) })
        }
        if (body != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(jsonMapper.writeValueAsBytes(body))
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

    private fun createUser(): String {
        return transaction.execute {
            val sequence = ++fixtureSequence
            val user = User.create(SocialProvider.KAKAO, "profile-user-$sequence", "회원$sequence")
            entityManager.persist(user)

            user.id
        }
    }

    // 업로드 완료 확인까지 끝난 사진 기록을 사진 API를 거치지 않고 만든다.
    private fun createImage(
        uploaderUserId: String,
        uploaded: Boolean = true,
    ): String {
        return transaction.execute {
            val image = Image.create(uploaderUserId, ImageContentType.JPEG, 1_000, clock.instant())
            if (uploaded) {
                image.markUploaded()
            }
            entityManager.persist(image)

            image.id
        }
    }

    private fun nicknameOf(
        userId: String,
    ): String? {
        return database.queryForObject("select nickname from users where id = ?", String::class.java, userId)
    }

    // 사진이 연결된 대상을 "종류:ID"로 돌려준다. 연결되지 않았으면 null이다.
    private fun targetOf(
        imageId: String,
    ): String? {
        return database.queryForObject("select target_type || ':' || target_id from images where id = ?", String::class.java, imageId)
    }

    private fun statusOf(
        imageId: String,
    ): String? {
        return database.queryForObject("select status from images where id = ?", String::class.java, imageId)
    }
}
