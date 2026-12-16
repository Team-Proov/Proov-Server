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
import proov.domain.s3.entity.StoredPhoto
import proov.domain.s3.enums.PhotoContentType
import proov.domain.s3.enums.PhotoTargetType
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.net.URI
import java.time.Duration
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// HTTP API 없이 다른 도메인이 호출하는 서비스라 직접 호출해 검증한다. 프로필, 모임, 인증 API가 붙으면 각 컨트롤러 테스트가 이어받는다.
@ApplyExtension(SpringExtension::class)
@Import(AdjustableClockConfig::class, FakeS3Config::class)
@TestPropertySource(properties = ["proov.s3.bucket=proov-test-photos", "proov.s3.cleanup-batch-size=2"])
class PhotoAttachmentServiceTest(
    @Autowired private val photoAttachmentService: PhotoAttachmentService,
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

        context("attach") {
            test("호출한 도메인의 트랜잭션 없이는 연결하지 않는다") {
                val photoId = createPhoto()

                shouldThrow<IllegalTransactionStateException> {
                    photoAttachmentService.attach(uploaderId, photoId, PhotoTargetType.VERIFICATION, firstTargetId)
                }
                targetIdOf(photoId) shouldBe null
            }

            test("없는 사진과 다른 회원이 올린 사진은 같은 PHOTO_NOT_FOUND로, 완료 확인 전 사진은 PHOTO_NOT_UPLOADED로 거절한다") {
                val photoId = createPhoto()
                val pendingId = createPhoto(uploaded = false)

                attachError(uploaderId, "not-tsid", firstTargetId) shouldBe ErrorCode.PHOTO_NOT_FOUND
                attachError(otherUserId, photoId, firstTargetId) shouldBe ErrorCode.PHOTO_NOT_FOUND
                attachError(uploaderId, pendingId, firstTargetId) shouldBe ErrorCode.PHOTO_NOT_UPLOADED
                targetIdOf(photoId) shouldBe null
            }

            test("같은 대상에 다시 연결하면 성공하고 다른 대상이나 다른 종류로는 PHOTO_ALREADY_ATTACHED로 거절한다") {
                val photoId = createPhoto()

                attachError(uploaderId, photoId, firstTargetId) shouldBe null
                attachError(uploaderId, photoId, firstTargetId) shouldBe null
                attachError(uploaderId, photoId, secondTargetId) shouldBe ErrorCode.PHOTO_ALREADY_ATTACHED
                attachError(uploaderId, photoId, firstTargetId, PhotoTargetType.PROFILE) shouldBe ErrorCode.PHOTO_ALREADY_ATTACHED
                targetIdOf(photoId) shouldBe firstTargetId
            }

            test("발급 후 24시간이 되기 직전까지 연결할 수 있고, 연결한 사진은 기한이 지나도 같은 대상의 재요청에 성공한다") {
                val attachedId = createPhoto()
                val expiredId = createPhoto()

                clock.advance(Duration.ofHours(24).minusNanos(1_000))
                attachError(uploaderId, attachedId, firstTargetId) shouldBe null

                clock.advance(Duration.ofNanos(1_000))
                attachError(uploaderId, expiredId, secondTargetId) shouldBe ErrorCode.PHOTO_NOT_FOUND
                attachError(uploaderId, attachedId, firstTargetId) shouldBe null
            }

            test("같은 사진을 서로 다른 대상에 동시에 연결하면 한 요청만 성공한다") {
                val photoId = createPhoto()
                val executor = Executors.newFixedThreadPool(2)
                val start = CountDownLatch(1)
                try {
                    val attempts = listOf(firstTargetId, secondTargetId).map { targetId ->
                        executor.submit(Callable {
                            start.await(5, TimeUnit.SECONDS)
                            attachError(uploaderId, photoId, targetId)
                        })
                    }
                    start.countDown()
                    val errors = attempts.map { it.get(10, TimeUnit.SECONDS) }

                    errors.count { it == null } shouldBe 1
                    errors.count { it == ErrorCode.PHOTO_ALREADY_ATTACHED } shouldBe 1
                } finally {
                    executor.shutdownNow()
                }
            }

            test("호출한 트랜잭션이 롤백되면 사진 연결도 함께 취소된다") {
                val photoId = createPhoto()

                transaction.executeWithoutResult { status ->
                    photoAttachmentService.attach(uploaderId, photoId, PhotoTargetType.VERIFICATION, firstTargetId)
                    status.setRollbackOnly()
                }

                targetIdOf(photoId) shouldBe null
                attachError(uploaderId, photoId, secondTargetId) shouldBe null
            }
        }

        context("replaceSingle과 detachAll") {
            test("한 장만 갖는 대상은 새 사진을 연결하면서 이전 사진을 정리 대상으로 분리한다") {
                val firstId = createPhoto()
                val secondId = createPhoto()
                transaction.executeWithoutResult { photoAttachmentService.replaceSingle(uploaderId, firstId, PhotoTargetType.PROFILE, uploaderId) }

                transaction.executeWithoutResult { status ->
                    photoAttachmentService.replaceSingle(uploaderId, secondId, PhotoTargetType.PROFILE, uploaderId)
                    status.setRollbackOnly()
                }
                targetIdOf(firstId) shouldBe uploaderId
                statusOf(secondId) shouldBe "UPLOADED"

                transaction.executeWithoutResult { photoAttachmentService.replaceSingle(uploaderId, secondId, PhotoTargetType.PROFILE, uploaderId) }
                transaction.executeWithoutResult { photoAttachmentService.replaceSingle(uploaderId, secondId, PhotoTargetType.PROFILE, uploaderId) }

                statusOf(firstId) shouldBe "DISCARDED"
                targetIdOf(firstId) shouldBe null
                statusOf(secondId) shouldBe "UPLOADED"
                photoAttachmentService.readByTargets(PhotoTargetType.PROFILE, listOf(uploaderId)).getValue(uploaderId).map { it.photoId } shouldBe listOf(secondId)
            }

            test("분리한 사진은 조회되지 않고 다시 연결할 수도 없으며 다른 대상의 사진은 그대로 둔다") {
                val detachedId = createPhoto()
                val keptId = createPhoto()
                attachError(uploaderId, detachedId, firstTargetId) shouldBe null
                attachError(uploaderId, keptId, secondTargetId) shouldBe null

                transaction.executeWithoutResult { photoAttachmentService.detachAll(PhotoTargetType.VERIFICATION, firstTargetId) }

                statusOf(detachedId) shouldBe "DISCARDED"
                attachError(uploaderId, detachedId, firstTargetId) shouldBe ErrorCode.PHOTO_NOT_FOUND
                photoAttachmentService.readByTargets(PhotoTargetType.VERIFICATION, listOf(firstTargetId, secondTargetId)).keys shouldBe setOf(secondTargetId)
                shouldThrow<IllegalTransactionStateException> { photoAttachmentService.detachAll(PhotoTargetType.VERIFICATION, secondTargetId) }
            }
        }

        context("readByTargets") {
            test("여러 대상의 사진을 대상별로 올린 순서대로 묶고 5분 동안 유효한 조회 주소를 붙인다") {
                val firstId = createPhoto()
                val secondId = createPhoto(contentType = PhotoContentType.PNG)
                val thirdId = createPhoto()
                val profileId = createPhoto()
                attachError(uploaderId, firstId, firstTargetId) shouldBe null
                attachError(uploaderId, secondId, firstTargetId) shouldBe null
                attachError(uploaderId, thirdId, secondTargetId) shouldBe null
                attachError(uploaderId, profileId, firstTargetId, PhotoTargetType.PROFILE) shouldBe null

                val photos = photoAttachmentService.readByTargets(PhotoTargetType.VERIFICATION, listOf(firstTargetId, secondTargetId, "0000000000099"))

                photos.keys shouldBe setOf(firstTargetId, secondTargetId)
                photos.getValue(firstTargetId).map { it.photoId } shouldBe listOf(firstId, secondId)
                photos.getValue(secondTargetId).map { it.photoId } shouldBe listOf(thirdId)
                val viewUrl = URI.create(photos.getValue(firstTargetId).last().url)
                viewUrl.host shouldBe "proov-test-photos.s3.ap-northeast-2.amazonaws.com"
                viewUrl.path shouldBe "/photos/$uploaderId/$secondId.png"
                viewUrl.query.contains("X-Amz-Expires=300") shouldBe true
                viewUrl.query.contains("X-Amz-SignedHeaders=host") shouldBe true
            }

            test("대상이 없거나 연결된 사진이 없으면 빈 결과를 준다") {
                createPhoto()

                photoAttachmentService.readByTargets(PhotoTargetType.PROFILE, emptyList()) shouldBe emptyMap()
                photoAttachmentService.readByTargets(PhotoTargetType.PROFILE, listOf(uploaderId)) shouldBe emptyMap()
            }
        }
    }

    // 업로드까지 끝난 사진 기록을 API를 거치지 않고 만든다.
    private fun createPhoto(
        uploaded: Boolean = true,
        contentType: PhotoContentType = PhotoContentType.JPEG,
    ): String {
        return transaction.execute {
            val storedPhoto = StoredPhoto.create(uploaderId, contentType, 1_000, clock.instant())
            if (uploaded) {
                storedPhoto.markUploaded()
            }
            entityManager.persist(storedPhoto)

            storedPhoto.id
        }
    }

    // 다른 도메인의 파사드처럼 트랜잭션을 열고 연결한다. 성공하면 null, 거절되면 오류 코드를 돌려준다.
    private fun attachError(
        userId: String,
        photoId: String,
        targetId: String,
        targetType: PhotoTargetType = PhotoTargetType.VERIFICATION,
    ): ErrorCode? {
        return try {
            transaction.executeWithoutResult { photoAttachmentService.attach(userId, photoId, targetType, targetId) }
            null
        } catch (exception: CustomException) {
            exception.errorCode as ErrorCode
        }
    }

    private fun targetIdOf(
        photoId: String,
    ): String? {
        return database.queryForObject("select target_id from stored_photos where id = ?", String::class.java, photoId)
    }

    private fun statusOf(
        photoId: String,
    ): String? {
        return database.queryForObject("select status from stored_photos where id = ?", String::class.java, photoId)
    }
}
