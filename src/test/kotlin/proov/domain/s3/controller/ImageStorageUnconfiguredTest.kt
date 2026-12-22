package proov.domain.s3.controller

import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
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

// S3 버킷을 설정하지 않은 기본 구성으로 서버를 띄운다. 버킷을 지정한 S3ControllerTest와 Spring 구성이 달라 파일을 나눈다.
@ApplyExtension(SpringExtension::class)
class ImageStorageUnconfiguredTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val transaction: TransactionTemplate,
    @Autowired private val entityManager: EntityManager,
    @Autowired private val database: JdbcTemplate,
) : IntegrationSpec() {
    init {
        test("버킷을 설정하지 않은 서버도 기동하며 사진 업로드와 주소 발급만 503 IMAGE_STORAGE_UNAVAILABLE로 응답하고 사진 기록을 남기지 않는다") {
            val userId = transaction.execute {
                val user = User.create(SocialProvider.KAKAO, "image-user", "사진회원")
                entityManager.persist(user)

                user.id
            }
            val body = jsonMapper.writeValueAsBytes(mapOf("contentType" to "image/jpeg", "contentLength" to 1_000))
            val image = ByteArrayOutputStream()
            ImageIO.write(BufferedImage(5, 4, BufferedImage.TYPE_INT_RGB), "png", image)
            val file = MockMultipartFile("file", "image.png", "image/png", image.toByteArray())
            val requests = listOf(
                multipart("/api/v1/s3/images").file(file),
                post("/api/v1/s3/images/upload-url").contentType(MediaType.APPLICATION_JSON).content(body),
            )

            for (request in requests) {
                val response = mockMvc.perform(request.with(jwt().jwt { it.subject(userId) })).andReturn().response
                response.status shouldBe 503
                jsonMapper.readTree(response.contentAsByteArray).path("code").asString() shouldBe "IMAGE_STORAGE_UNAVAILABLE"
            }
            database.queryForObject("select count(*) from images", Long::class.java) shouldBe 0L
            mockMvc.perform(get("/api/v1/users/me").with(jwt().jwt { it.subject(userId) })).andReturn().response.status shouldBe 200
        }
    }
}
