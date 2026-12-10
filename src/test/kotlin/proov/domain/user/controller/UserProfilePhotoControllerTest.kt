package proov.domain.user.controller

import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import proov.common.IntegrationSpec
import proov.config.PhotoSigningTestConfig
import proov.domain.s3.service.PhotoStorageService
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.user.repository.UserRepository
import tools.jackson.databind.json.JsonMapper
import java.util.UUID

@ApplyExtension(SpringExtension::class)
@Import(PhotoSigningTestConfig::class)
@TestPropertySource(properties = ["proov.s3.bucket=proov-test-photos"])
class UserProfilePhotoControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val users: UserRepository,
    @Autowired private val storage: PhotoStorageService,
    @Autowired private val json: JsonMapper,
) : IntegrationSpec() {
    init {
        test("사진 및 닉네임을 함께 저장하고 생략한 사진을 유지한 뒤 기본 이미지로 되돌린다") {
            val user = member("프로필 회원")
            val photo = ready(user.id)
            val saved = patchProfile(user.id, mapOf("nickname" to "바뀐 닉네임", "photoId" to photo))

            saved.status shouldBe 200
            val profile = json.readTree(saved.contentAsString).path("data")
            profile.path("nickname").asString() shouldBe "바뀐 닉네임"
            profile.path("photo").path("url").asString().contains("X-Amz-Expires=300") shouldBe true
            patchProfile(user.id, mapOf("nickname" to "닉네임만")).status shouldBe 200
            val after = getProfile(user.id)
            json.readTree(after.contentAsString).path("data").path("photo").path("photoId").asString() shouldBe photo.toString()

            repeat(2) { patchProfile(user.id, mapOf("resetPhoto" to true)).status shouldBe 200 }
            json.readTree(getProfile(user.id).contentAsString).path("data").path("photo").path("photoId").isMissingNode shouldBe true
        }

        test("다른 회원 사진으로 바꾸려 하면 닉네임 변경도 롤백되고 내 사진과 이름을 유지한다") {
            val owner = member("사진 소유자")
            val editor = member("수정자")
            val ownerPhoto = ready(owner.id)
            val myPhoto = ready(editor.id)
            patchProfile(editor.id, mapOf("photoId" to myPhoto)).status shouldBe 200

            patchProfile(editor.id, mapOf("nickname" to "임시 이름", "photoId" to ownerPhoto)).status shouldBe 404

            val profile = json.readTree(getProfile(editor.id).contentAsString).path("data")
            profile.path("nickname").asString() shouldBe "수정자"
            profile.path("photo").path("photoId").asString() shouldBe myPhoto.toString()
            patchProfile(editor.id, mapOf("photoId" to myPhoto, "resetPhoto" to true)).status shouldBe 400
            patchProfile(editor.id, emptyMap()).status shouldBe 400
        }
    }

    private fun member(
        nickname: String,
    ): User {
        return users.saveAndFlush(User.create(SocialProvider.APPLE, UUID.randomUUID().toString(), nickname, nickname))
    }

    private fun ready(
        userId: String,
    ): UUID {
        val id = storage.reserve(userId)
        storage.markUploaded(userId, id)

        return id
    }

    private fun getProfile(
        userId: String,
    ): MockHttpServletResponse {
        return mockMvc.get(PATH) { with(jwt().jwt { it.subject(userId) }) }.andReturn().response
    }

    private fun patchProfile(
        userId: String,
        fields: Map<String, Any>,
    ): MockHttpServletResponse {
        return mockMvc.patch(PATH) {
            with(jwt().jwt { it.subject(userId) })
            contentType = MediaType.APPLICATION_JSON
            content = json.writeValueAsString(fields)
        }.andReturn().response
    }

    companion object {
        private const val PATH = "/api/v1/users/me"
    }
}
