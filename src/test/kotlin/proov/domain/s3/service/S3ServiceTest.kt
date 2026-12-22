package proov.domain.s3.service

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.TestPropertySource
import org.springframework.transaction.IllegalTransactionStateException
import org.springframework.transaction.support.TransactionTemplate
import proov.common.IntegrationSpec
import proov.config.AdjustableClock
import proov.config.AdjustableClockConfig
import proov.config.FakeS3Config
import proov.domain.s3.entity.Image
import proov.domain.s3.enums.ImageContentType
import proov.domain.s3.enums.ImageTargetType
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.net.URI
import java.time.Duration
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// 업로드는 S3ControllerTest가 API로 검증한다. 다른 도메인이 호출하는 연결과 조회는 HTTP API가 없어 직접 호출해 검증하고, 프로필, 모임, 인증 API가 붙으면 각 컨트롤러 테스트가 이어받는다.
@ApplyExtension(SpringExtension::class)
@Import(AdjustableClockConfig::class, FakeS3Config::class)
@TestPropertySource(properties = ["proov.s3.bucket=proov-test-images", "proov.s3.cleanup-batch-size=2"])
class S3ServiceTest(
    @Autowired private val s3Service: S3Service,
    @Autowired private val transaction: TransactionTemplate,
    @Autowired private val entityManager: EntityManager,
    @Autowired private val database: JdbcTemplate,
    @Autowired private val clock: AdjustableClock,
) : IntegrationSpec() {
    private val uploaderId = "0000000000001"
    private val otherUserId = "0000000000002"
    private val firstTargetId = "0000000000011"
    private val secondTargetId = "0000000000012"

    init {
        beforeEach {
            clock.reset(Instant.parse("2026-12-12T03:00:00Z"))
        }

        context("attachImage") {
            test("호출한 도메인의 트랜잭션 없이는 연결하지 않는다") {
                val imageId = createImage()

                shouldThrow<IllegalTransactionStateException> {
                    s3Service.attachImage(uploaderId, imageId, ImageTargetType.VERIFICATION, firstTargetId)
                }
                targetIdOf(imageId) shouldBe null
            }

            test("없는 사진과 다른 회원이 올린 사진은 같은 IMAGE_NOT_FOUND로, 완료 확인 전 사진은 IMAGE_NOT_UPLOADED로 거절한다") {
                val imageId = createImage()
                val pendingId = createImage(uploaded = false)

                attachError(uploaderId, "not-tsid", firstTargetId) shouldBe ErrorCode.IMAGE_NOT_FOUND
                attachError(otherUserId, imageId, firstTargetId) shouldBe ErrorCode.IMAGE_NOT_FOUND
                attachError(uploaderId, pendingId, firstTargetId) shouldBe ErrorCode.IMAGE_NOT_UPLOADED
                targetIdOf(imageId) shouldBe null
            }

            test("같은 대상에 다시 연결하면 성공하고 다른 대상이나 다른 종류로는 IMAGE_ALREADY_ATTACHED로 거절한다") {
                val imageId = createImage()

                attachError(uploaderId, imageId, firstTargetId) shouldBe null
                attachError(uploaderId, imageId, firstTargetId) shouldBe null
                attachError(uploaderId, imageId, secondTargetId) shouldBe ErrorCode.IMAGE_ALREADY_ATTACHED
                attachError(uploaderId, imageId, firstTargetId, ImageTargetType.PROFILE) shouldBe ErrorCode.IMAGE_ALREADY_ATTACHED
                targetIdOf(imageId) shouldBe firstTargetId
            }

            test("발급 후 24시간이 되기 직전까지 연결할 수 있고, 연결한 사진은 기한이 지나도 같은 대상의 재요청에 성공한다") {
                val attachedId = createImage()
                val expiredId = createImage()

                clock.advance(Duration.ofHours(24).minusNanos(1_000))
                attachError(uploaderId, attachedId, firstTargetId) shouldBe null

                clock.advance(Duration.ofNanos(1_000))
                attachError(uploaderId, expiredId, secondTargetId) shouldBe ErrorCode.IMAGE_NOT_FOUND
                attachError(uploaderId, attachedId, firstTargetId) shouldBe null
            }

            test("같은 사진을 서로 다른 대상에 동시에 연결하면 한 요청만 성공한다") {
                val imageId = createImage()
                val executor = Executors.newFixedThreadPool(2)
                val start = CountDownLatch(1)
                try {
                    val attempts = listOf(firstTargetId, secondTargetId).map { targetId ->
                        executor.submit(Callable {
                            start.await(5, TimeUnit.SECONDS)
                            attachError(uploaderId, imageId, targetId)
                        })
                    }
                    start.countDown()
                    val errors = attempts.map { it.get(10, TimeUnit.SECONDS) }

                    errors.count { it == null } shouldBe 1
                    errors.count { it == ErrorCode.IMAGE_ALREADY_ATTACHED } shouldBe 1
                } finally {
                    executor.shutdownNow()
                }
            }

            test("호출한 트랜잭션이 롤백되면 사진 연결도 함께 취소된다") {
                val imageId = createImage()

                transaction.executeWithoutResult { status ->
                    s3Service.attachImage(uploaderId, imageId, ImageTargetType.VERIFICATION, firstTargetId)
                    status.setRollbackOnly()
                }

                targetIdOf(imageId) shouldBe null
                attachError(uploaderId, imageId, secondTargetId) shouldBe null
            }
        }

        context("replaceImage와 detachAllImages") {
            test("한 장만 갖는 대상은 새 사진을 연결하면서 이전 사진을 정리 대상으로 분리한다") {
                val firstId = createImage()
                val secondId = createImage()
                transaction.executeWithoutResult {
                    s3Service.replaceImage(uploaderId, firstId, ImageTargetType.PROFILE, uploaderId)
                }

                transaction.executeWithoutResult { status ->
                    s3Service.replaceImage(uploaderId, secondId, ImageTargetType.PROFILE, uploaderId)
                    status.setRollbackOnly()
                }
                targetIdOf(firstId) shouldBe uploaderId
                statusOf(secondId) shouldBe "UPLOADED"

                transaction.executeWithoutResult {
                    s3Service.replaceImage(uploaderId, secondId, ImageTargetType.PROFILE, uploaderId)
                }
                transaction.executeWithoutResult {
                    s3Service.replaceImage(uploaderId, secondId, ImageTargetType.PROFILE, uploaderId)
                }

                statusOf(firstId) shouldBe "DISCARDED"
                targetIdOf(firstId) shouldBe null
                statusOf(secondId) shouldBe "UPLOADED"
                s3Service.getImagesByTargets(ImageTargetType.PROFILE, listOf(uploaderId)).getValue(uploaderId).map { it.imageId } shouldBe listOf(secondId)
            }

            test("분리한 사진은 조회되지 않고 다시 연결할 수도 없으며 다른 대상의 사진은 그대로 둔다") {
                val detachedId = createImage()
                val keptId = createImage()
                attachError(uploaderId, detachedId, firstTargetId) shouldBe null
                attachError(uploaderId, keptId, secondTargetId) shouldBe null

                transaction.executeWithoutResult {
                    s3Service.detachAllImages(ImageTargetType.VERIFICATION, firstTargetId)
                }

                statusOf(detachedId) shouldBe "DISCARDED"
                attachError(uploaderId, detachedId, firstTargetId) shouldBe ErrorCode.IMAGE_NOT_FOUND
                s3Service.getImagesByTargets(ImageTargetType.VERIFICATION, listOf(firstTargetId, secondTargetId)).keys shouldBe setOf(secondTargetId)
                shouldThrow<IllegalTransactionStateException> { s3Service.detachAllImages(ImageTargetType.VERIFICATION, secondTargetId) }
            }
        }

        context("getImagesByTargets") {
            test("여러 대상의 사진을 대상별로 올린 순서대로 묶고 5분 동안 유효한 조회 주소를 붙인다") {
                val firstId = createImage()
                val secondId = createImage(contentType = ImageContentType.PNG)
                val thirdId = createImage()
                val profileId = createImage()
                attachError(uploaderId, firstId, firstTargetId) shouldBe null
                attachError(uploaderId, secondId, firstTargetId) shouldBe null
                attachError(uploaderId, thirdId, secondTargetId) shouldBe null
                attachError(uploaderId, profileId, firstTargetId, ImageTargetType.PROFILE) shouldBe null

                val images = s3Service.getImagesByTargets(ImageTargetType.VERIFICATION, listOf(firstTargetId, secondTargetId, "0000000000099"))

                images.keys shouldBe setOf(firstTargetId, secondTargetId)
                images.getValue(firstTargetId).map { it.imageId } shouldBe listOf(firstId, secondId)
                images.getValue(secondTargetId).map { it.imageId } shouldBe listOf(thirdId)
                val viewUrl = URI.create(images.getValue(firstTargetId).last().url)
                viewUrl.host shouldBe "proov-test-images.s3.ap-northeast-2.amazonaws.com"
                viewUrl.path shouldBe "/images/$uploaderId/$secondId.png"
                viewUrl.query.contains("X-Amz-Expires=300") shouldBe true
                viewUrl.query.contains("X-Amz-SignedHeaders=host") shouldBe true
            }

            test("대상이 없거나 연결된 사진이 없으면 빈 결과를 준다") {
                createImage()

                s3Service.getImagesByTargets(ImageTargetType.PROFILE, emptyList()) shouldBe emptyMap()
                s3Service.getImagesByTargets(ImageTargetType.PROFILE, listOf(uploaderId)) shouldBe emptyMap()
            }
        }
    }

    // 업로드까지 끝난 사진 기록을 API를 거치지 않고 만든다.
    private fun createImage(
        uploaded: Boolean = true,
        contentType: ImageContentType = ImageContentType.JPEG,
    ): String {
        return transaction.execute {
            val image = Image.create(uploaderId, contentType, 1_000, clock.instant())
            if (uploaded) {
                image.markUploaded()
            }
            entityManager.persist(image)

            image.id
        }
    }

    // 다른 도메인의 파사드처럼 트랜잭션을 열고 연결한다. 성공하면 null, 거절되면 오류 코드를 돌려준다.
    private fun attachError(
        userId: String,
        imageId: String,
        targetId: String,
        targetType: ImageTargetType = ImageTargetType.VERIFICATION,
    ): ErrorCode? {
        return try {
            transaction.executeWithoutResult { s3Service.attachImage(userId, imageId, targetType, targetId) }
            null
        } catch (exception: CustomException) {
            exception.errorCode as ErrorCode
        }
    }

    private fun targetIdOf(
        imageId: String,
    ): String? {
        return database.queryForObject("select target_id from images where id = ?", String::class.java, imageId)
    }

    private fun statusOf(
        imageId: String,
    ): String? {
        return database.queryForObject("select status from images where id = ?", String::class.java, imageId)
    }
}
