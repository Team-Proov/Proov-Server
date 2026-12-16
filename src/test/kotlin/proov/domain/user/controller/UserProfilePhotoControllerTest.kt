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
import proov.domain.s3.entity.StoredPhoto
import proov.domain.s3.enums.PhotoContentType
import proov.domain.s3.enums.PhotoTargetType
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

// 프로필 사진은 사진 저장소 대역과 버킷 설정이 필요해 닉네임만 다루는 AuthControllerTest와 구성을 나눈다.
@ApplyExtension(SpringExtension::class)
@Import(AdjustableClockConfig::class, FakeS3Config::class)
@TestPropertySource(properties = ["proov.s3.bucket=proov-test-photos"])
class UserProfilePhotoControllerTest(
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
            test("프로필 사진을 설정하지 않았으면 profilePhoto를 null로 반환한다") {
                val userId = createUser()

                val profile = data(call(HttpMethod.GET, userId))

                profile.properties().map { it.key }.toSet() shouldBe setOf("id", "nickname", "timeZone", "profilePhoto")
                profile.path("id").asString() shouldBe userId
                profile.path("profilePhoto").isNull shouldBe true
            }

            test("내 프로필 사진의 ID와 조회 주소를 반환하고 다른 회원의 사진은 섞지 않는다") {
                val userId = createUser()
                val otherUserId = createUser()
                val photoId = createPhoto(userId)
                val otherPhotoId = createPhoto(otherUserId)
                call(HttpMethod.PATCH, userId, mapOf("photoId" to photoId)).status shouldBe 200
                call(HttpMethod.PATCH, otherUserId, mapOf("photoId" to otherPhotoId)).status shouldBe 200

                val profilePhoto = data(call(HttpMethod.GET, userId)).path("profilePhoto")

                profilePhoto.properties().map { it.key }.toSet() shouldBe setOf("photoId", "url")
                profilePhoto.path("photoId").asString() shouldBe photoId
                URI.create(profilePhoto.path("url").asString()).path shouldBe "/photos/$userId/$photoId.jpg"
                data(call(HttpMethod.GET, otherUserId)).path("profilePhoto").path("photoId").asString() shouldBe otherPhotoId
            }
        }

        context("PATCH /api/v1/users/me") {
            test("사진만 보내면 닉네임은 그대로 두고 프로필 사진을 연결해 변경 뒤 프로필을 반환한다") {
                val userId = createUser()
                val nickname = nicknameOf(userId)
                val photoId = createPhoto(userId)

                val response = call(HttpMethod.PATCH, userId, mapOf("photoId" to photoId))

                response.status shouldBe 200
                data(response).path("nickname").asString() shouldBe nickname
                data(response).path("profilePhoto").path("photoId").asString() shouldBe photoId
                targetOf(photoId) shouldBe "PROFILE:$userId"
            }

            test("닉네임과 사진을 함께 보내면 한 번에 바꾼다") {
                val userId = createUser()
                val photoId = createPhoto(userId)

                val response = call(HttpMethod.PATCH, userId, mapOf("nickname" to "  새   이름 ", "photoId" to photoId))

                response.status shouldBe 200
                data(response).path("nickname").asString() shouldBe "새 이름"
                data(response).path("profilePhoto").path("photoId").asString() shouldBe photoId
                data(call(HttpMethod.GET, userId)).path("nickname").asString() shouldBe "새 이름"
            }

            test("시간대와 사진을 함께 보내면 둘 다 바꾸고 사진이 거절되면 시간대도 바꾸지 않는다") {
                val userId = createUser()
                val photoId = createPhoto(userId)

                val response = call(HttpMethod.PATCH, userId, mapOf("timeZone" to "Europe/Rome", "photoId" to photoId))

                response.status shouldBe 200
                data(response).path("timeZone").asString() shouldBe "Europe/Rome"
                data(response).path("profilePhoto").path("photoId").asString() shouldBe photoId
                code(call(HttpMethod.PATCH, userId, mapOf("timeZone" to "Asia/Tokyo", "photoId" to "not-tsid"))) shouldBe "PHOTO_NOT_FOUND"
                data(call(HttpMethod.GET, userId)).path("timeZone").asString() shouldBe "Europe/Rome"
                call(HttpMethod.PATCH, userId, mapOf("timeZone" to "Asia/Tokyo")).status shouldBe 200
                data(call(HttpMethod.GET, userId)).path("profilePhoto").path("photoId").asString() shouldBe photoId
            }

            test("닉네임만 보내면 프로필 사진은 그대로 둔다") {
                val userId = createUser()
                val photoId = createPhoto(userId)
                call(HttpMethod.PATCH, userId, mapOf("photoId" to photoId)).status shouldBe 200

                val response = call(HttpMethod.PATCH, userId, mapOf("nickname" to "새 이름"))

                response.status shouldBe 200
                data(response).path("nickname").asString() shouldBe "새 이름"
                data(response).path("profilePhoto").path("photoId").asString() shouldBe photoId
            }

            test("새 사진으로 바꾸면 이전 사진은 정리 대상이 되고 같은 사진을 다시 보내도 성공한다") {
                val userId = createUser()
                val previousPhotoId = createPhoto(userId)
                val newPhotoId = createPhoto(userId)
                call(HttpMethod.PATCH, userId, mapOf("photoId" to previousPhotoId)).status shouldBe 200

                call(HttpMethod.PATCH, userId, mapOf("photoId" to newPhotoId)).status shouldBe 200
                val response = call(HttpMethod.PATCH, userId, mapOf("photoId" to newPhotoId))

                response.status shouldBe 200
                data(response).path("profilePhoto").path("photoId").asString() shouldBe newPhotoId
                statusOf(previousPhotoId) shouldBe "DISCARDED"
                statusOf(newPhotoId) shouldBe "UPLOADED"
            }

            test("resetPhoto가 true면 기본 이미지로 되돌리고 사진이 없는 회원이 다시 요청해도 성공한다") {
                val userId = createUser()
                val photoId = createPhoto(userId)
                call(HttpMethod.PATCH, userId, mapOf("photoId" to photoId)).status shouldBe 200

                val response = call(HttpMethod.PATCH, userId, mapOf("resetPhoto" to true))

                response.status shouldBe 200
                data(response).path("profilePhoto").isNull shouldBe true
                statusOf(photoId) shouldBe "DISCARDED"
                call(HttpMethod.PATCH, userId, mapOf("resetPhoto" to true)).status shouldBe 200
                data(call(HttpMethod.GET, userId)).path("profilePhoto").isNull shouldBe true
            }

            test("사진 교체와 기본 이미지 복귀를 함께 보내거나 바꿀 항목이 없으면 400으로 거절한다") {
                val userId = createUser()
                val photoId = createPhoto(userId)
                val invalidBodies = listOf(
                    mapOf("photoId" to photoId, "resetPhoto" to true),
                    emptyMap<String, Any>(),
                    mapOf("resetPhoto" to false),
                    mapOf("nickname" to null, "photoId" to null),
                )

                for (body in invalidBodies) {
                    val response = call(HttpMethod.PATCH, userId, body)
                    response.status shouldBe 400
                    code(response) shouldBe "INVALID_INPUT"
                }
                targetOf(photoId) shouldBe null
            }

            test("쓸 수 없는 사진이면 사진 서비스의 오류로 거절하고 함께 보낸 닉네임도 바꾸지 않는다") {
                val userId = createUser()
                val otherUserId = createUser()
                val nickname = nicknameOf(userId)
                val otherUserPhotoId = createPhoto(otherUserId)
                val pendingPhotoId = createPhoto(userId, uploaded = false)
                val attachedPhotoId = createPhoto(userId)
                transaction.executeWithoutResult {
                    entityManager.find(StoredPhoto::class.java, attachedPhotoId).attachTo(PhotoTargetType.VERIFICATION, "0000000000011")
                }
                val rejections = linkedMapOf(
                    "not-tsid" to "PHOTO_NOT_FOUND",
                    otherUserPhotoId to "PHOTO_NOT_FOUND",
                    pendingPhotoId to "PHOTO_NOT_UPLOADED",
                    attachedPhotoId to "PHOTO_ALREADY_ATTACHED",
                )

                rejections.forEach { (photoId, errorCode) ->
                    code(call(HttpMethod.PATCH, userId, mapOf("nickname" to "바뀌면 안 됨", "photoId" to photoId))) shouldBe errorCode
                }
                nicknameOf(userId) shouldBe nickname
                data(call(HttpMethod.GET, userId)).path("profilePhoto").isNull shouldBe true
                targetOf(otherUserPhotoId) shouldBe null
            }

            test("닉네임이 중복이면 함께 보낸 사진도 연결하지 않고 기존 프로필 사진을 유지한다") {
                val userId = createUser()
                val otherUserId = createUser()
                val currentPhotoId = createPhoto(userId)
                val newPhotoId = createPhoto(userId)
                call(HttpMethod.PATCH, userId, mapOf("photoId" to currentPhotoId)).status shouldBe 200

                val response = call(HttpMethod.PATCH, userId, mapOf("nickname" to nicknameOf(otherUserId), "photoId" to newPhotoId))

                response.status shouldBe 409
                code(response) shouldBe "NICKNAME_TAKEN"
                targetOf(newPhotoId) shouldBe null
                statusOf(currentPhotoId) shouldBe "UPLOADED"
                data(call(HttpMethod.GET, userId)).path("profilePhoto").path("photoId").asString() shouldBe currentPhotoId
            }

            test("같은 회원이 서로 다른 사진으로 동시에 바꿔도 프로필 사진은 한 장만 남는다") {
                val userId = createUser()
                val photoIds = listOf(createPhoto(userId), createPhoto(userId))
                val executor = Executors.newFixedThreadPool(2)
                val start = CountDownLatch(1)
                try {
                    val responses = photoIds.map { photoId ->
                        executor.submit(Callable {
                            start.await(5, TimeUnit.SECONDS)
                            call(HttpMethod.PATCH, userId, mapOf("photoId" to photoId))
                        })
                    }
                    start.countDown()

                    responses.map { it.get(15, TimeUnit.SECONDS).status } shouldBe listOf(200, 200)
                    photoIds.map { statusOf(it) }.toSet() shouldBe setOf("DISCARDED", "UPLOADED")
                    val profilePhotoId = data(call(HttpMethod.GET, userId)).path("profilePhoto").path("photoId").asString()
                    statusOf(profilePhotoId) shouldBe "UPLOADED"
                } finally {
                    executor.shutdownNow()
                }
            }

            test("로그인하지 않았거나 토큰의 회원이 없으면 401로 응답하고 사진을 연결하지 않는다") {
                val userId = createUser()
                val photoId = createPhoto(userId)

                call(HttpMethod.PATCH, null, mapOf("photoId" to photoId)).status shouldBe 401
                call(HttpMethod.PATCH, "missing-user", mapOf("photoId" to photoId)).status shouldBe 401
                call(HttpMethod.GET, "missing-user").status shouldBe 401
                targetOf(photoId) shouldBe null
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
    private fun createPhoto(
        uploaderUserId: String,
        uploaded: Boolean = true,
    ): String {
        return transaction.execute {
            val storedPhoto = StoredPhoto.create(uploaderUserId, PhotoContentType.JPEG, 1_000, clock.instant())
            if (uploaded) {
                storedPhoto.markUploaded()
            }
            entityManager.persist(storedPhoto)

            storedPhoto.id
        }
    }

    private fun nicknameOf(
        userId: String,
    ): String? {
        return database.queryForObject("select nickname from users where id = ?", String::class.java, userId)
    }

    // 사진이 연결된 대상을 "종류:ID"로 돌려준다. 연결되지 않았으면 null이다.
    private fun targetOf(
        photoId: String,
    ): String? {
        return database.queryForObject("select target_type || ':' || target_id from stored_photos where id = ?", String::class.java, photoId)
    }

    private fun statusOf(
        photoId: String,
    ): String? {
        return database.queryForObject("select status from stored_photos where id = ?", String::class.java, photoId)
    }
}
