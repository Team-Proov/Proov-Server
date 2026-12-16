package proov.domain.s3.controller

import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.transaction.support.TransactionTemplate
import proov.common.IntegrationSpec
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import tools.jackson.databind.json.JsonMapper
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

// S3 버킷을 설정하지 않은 기본 구성으로 서버를 띄운다. 버킷을 지정한 PhotoControllerTest와 Spring 구성이 달라 파일을 나눈다.
@ApplyExtension(SpringExtension::class)
class PhotoStorageUnconfiguredTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val transaction: TransactionTemplate,
    @Autowired private val entityManager: EntityManager,
) : IntegrationSpec() {
    init {
        test("버킷을 설정하지 않은 서버도 기동하며 사진 업로드와 주소 발급만 503 PHOTO_STORAGE_UNAVAILABLE로 응답한다") {
            val userId = transaction.execute {
                val user = User.create(SocialProvider.KAKAO, "photo-user", "사진회원")
                entityManager.persist(user)

                user.id
            }
            val body = jsonMapper.writeValueAsBytes(mapOf("contentType" to "image/jpeg", "contentLength" to 1_000))
            val photo = ByteArrayOutputStream()
            ImageIO.write(BufferedImage(5, 4, BufferedImage.TYPE_INT_RGB), "png", photo)
            val file = MockMultipartFile("file", "photo.png", "image/png", photo.toByteArray())
            val requests = listOf(
                multipart("/api/v1/s3/photos").file(file),
                post("/api/v1/s3/photos/upload-url").contentType(MediaType.APPLICATION_JSON).content(body),
            )

            for (request in requests) {
                val response = mockMvc.perform(request.with(jwt().jwt { it.subject(userId) })).andReturn().response
                response.status shouldBe 503
                jsonMapper.readTree(response.contentAsByteArray).path("code").asString() shouldBe "PHOTO_STORAGE_UNAVAILABLE"
            }
            mockMvc.perform(get("/api/v1/users/me").with(jwt().jwt { it.subject(userId) })).andReturn().response.status shouldBe 200
        }
    }
}
