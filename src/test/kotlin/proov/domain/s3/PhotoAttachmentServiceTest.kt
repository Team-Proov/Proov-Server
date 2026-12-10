package proov.domain.s3

import com.ninjasquad.springmockk.MockkBean
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import io.mockk.every
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.TestPropertySource
import org.springframework.transaction.IllegalTransactionStateException
import org.springframework.transaction.support.TransactionTemplate
import proov.common.IntegrationSpec
import proov.config.PhotoSigningTestConfig
import proov.domain.s3.component.PhotoCleanupScheduler
import proov.domain.s3.enums.PhotoTargetType
import proov.domain.s3.repository.StoredPhotoRepository
import proov.domain.s3.service.PhotoAttachmentService
import proov.domain.s3.service.PhotoStorageService
import proov.domain.user.event.UserWithdrawn
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import software.amazon.awssdk.core.exception.SdkClientException
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3.model.DeleteObjectResponse
import java.net.URI
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.function.Consumer

@ApplyExtension(SpringExtension::class)
@Import(PhotoSigningTestConfig::class)
@TestPropertySource(properties = ["proov.s3.bucket=proov-test-photos"])
class PhotoAttachmentServiceTest(
    @Autowired private val attachments: PhotoAttachmentService,
    @Autowired private val storage: PhotoStorageService,
    @Autowired private val photos: StoredPhotoRepository,
    @Autowired private val scheduler: PhotoCleanupScheduler,
    @Autowired private val transaction: TransactionTemplate,
    @Autowired private val jdbc: JdbcTemplate,
    @Autowired private val events: ApplicationEventPublisher,
) : IntegrationSpec() {
    @field:MockkBean
    private lateinit var s3: S3Client

    init {
        test("소유자의 업로드가 끝난 사진만 연결하며 실패한 도메인 저장은 첨부도 롤백한다") {
            val photoId = storage.reserve(OWNER)
            shouldThrow<IllegalTransactionStateException> {
                attachments.attach(OWNER, photoId, PhotoTargetType.VERIFICATION, FIRST)
            }
            shouldThrow<CustomException> { attach(OWNER, photoId, FIRST) }.errorCode shouldBe ErrorCode.RESOURCE_NOT_FOUND
            storage.markUploaded(OWNER, photoId)
            shouldThrow<CustomException> { attach(OTHER, photoId, FIRST) }.errorCode shouldBe ErrorCode.RESOURCE_NOT_FOUND
            transaction.executeWithoutResult {
                attachments.attach(OWNER, photoId, PhotoTargetType.VERIFICATION, FIRST)
                it.setRollbackOnly()
            }

            photos.findById(photoId).orElseThrow().targetId shouldBe null
            expire(photoId)
            shouldThrow<CustomException> { attach(OWNER, photoId, FIRST) }.errorCode shouldBe ErrorCode.RESOURCE_NOT_FOUND
        }

        test("하나의 첨부는 동일 대상으로 재시도할 수 있고 다른 용도로 이동하지 않는다") {
            val photoId = ready()
            attach(OWNER, photoId, FIRST)
            attach(OWNER, photoId, FIRST)
            shouldThrow<CustomException> {
                transaction.executeWithoutResult {
                    attachments.attach(OWNER, photoId, PhotoTargetType.PROFILE, OWNER)
                }
            }.errorCode shouldBe ErrorCode.CONFLICT

            val files = attachments.readByTargets(PhotoTargetType.VERIFICATION, listOf(FIRST, SECOND)).getValue(FIRST)
            files.single().photoId shouldBe photoId
            val url = URI.create(files.single().url)
            url.path.endsWith("/photos/$OWNER/$photoId") shouldBe true
            url.query.contains("X-Amz-Expires=300") shouldBe true
            attachments.readByTargets(PhotoTargetType.PROFILE, listOf(OWNER)).isEmpty() shouldBe true
        }

        test("같은 사진의 동시 연결은 한 대상만 저장한다") {
            val photoId = ready()
            val start = CountDownLatch(1)
            val pool = Executors.newFixedThreadPool(2)
            try {
                val futures = listOf(FIRST, SECOND).map { target ->
                    pool.submit(
                        Callable {
                            start.await()
                            try {
                                attach(OWNER, photoId, target)
                                null
                            } catch (exception: CustomException) {
                                exception.errorCode
                            }
                        },
                    )
                }
                start.countDown()
                val results = futures.map { it.get(10, TimeUnit.SECONDS) }
                results.count { it == null } shouldBe 1
                results.count { it == ErrorCode.CONFLICT } shouldBe 1
            } finally {
                pool.shutdownNow()
            }
        }

        test("프로필 사진 교체와 기본 이미지 복귀는 도메인 트랜잭션에서 확정된다") {
            val first = ready()
            val second = ready()
            transaction.executeWithoutResult {
                attachments.replaceSingle(OWNER, first, PhotoTargetType.PROFILE, OWNER)
            }
            transaction.executeWithoutResult {
                attachments.replaceSingle(OWNER, second, PhotoTargetType.PROFILE, OWNER)
                it.setRollbackOnly()
            }
            photos.findById(first).orElseThrow().targetId shouldBe OWNER
            transaction.executeWithoutResult {
                attachments.replaceSingle(OWNER, second, PhotoTargetType.PROFILE, OWNER)
            }
            transaction.executeWithoutResult {
                attachments.replaceSingle(OWNER, second, PhotoTargetType.PROFILE, OWNER)
            }

            photos.findById(first).orElseThrow().deleting shouldBe true
            photos.findById(second).orElseThrow().deleting shouldBe false
            transaction.executeWithoutResult { attachments.detachAll(PhotoTargetType.PROFILE, OWNER) }
            attachments.readByTargets(PhotoTargetType.PROFILE, listOf(OWNER)).isEmpty() shouldBe true
        }

        test("탈퇴가 확정되면 첨부 URL 발급을 차단하고 전송 중인 파일의 정리 기한은 유지한다") {
            val uploaded = ready()
            val uploading = storage.reserve(OWNER)
            val originalExpiry = photos.findById(uploading).orElseThrow().cleanupAfter
            attach(OWNER, uploaded, FIRST)

            transaction.executeWithoutResult {
                events.publishEvent(UserWithdrawn(OWNER))
                it.setRollbackOnly()
            }
            photos.findById(uploaded).orElseThrow().targetId shouldBe FIRST
            transaction.executeWithoutResult { events.publishEvent(UserWithdrawn(OWNER)) }

            attachments.readByTargets(PhotoTargetType.VERIFICATION, listOf(FIRST)).isEmpty() shouldBe true
            photos.findById(uploaded).orElseThrow().deleting shouldBe true
            photos.findById(uploading).orElseThrow().cleanupAfter shouldBe originalExpiry
            shouldThrow<CustomException> { storage.markUploaded(OWNER, uploading) }
        }

        test("S3 삭제 실패는 다시 선점할 수 있고 첨부가 유지된 파일은 정리하지 않는다") {
            val pending = ready()
            val retained = ready()
            attach(OWNER, retained, FIRST)
            expire(pending)
            every { s3.deleteObject(any<Consumer<DeleteObjectRequest.Builder>>()) } throws
                SdkClientException.create("unavailable")

            scheduler.deleteExpiredPhotos()

            photos.findById(pending).orElseThrow().deleting shouldBe true
            expire(pending)
            every { s3.deleteObject(any<Consumer<DeleteObjectRequest.Builder>>()) } returns DeleteObjectResponse.builder().build()
            scheduler.deleteExpiredPhotos()

            photos.existsById(pending) shouldBe false
            photos.findById(retained).orElseThrow().targetId shouldBe FIRST
        }
    }

    private fun ready(): UUID {
        val id = storage.reserve(OWNER)
        storage.markUploaded(OWNER, id)

        return id
    }

    private fun attach(
        owner: String,
        photoId: UUID,
        target: String,
    ) {
        transaction.executeWithoutResult {
            attachments.attach(owner, photoId, PhotoTargetType.VERIFICATION, target)
        }
    }

    private fun expire(
        photoId: UUID,
    ) {
        jdbc.update("update stored_photos set cleanup_after = current_timestamp - interval '1 second' where id = ?", photoId)
    }

    companion object {
        private const val OWNER = "0000000000001"
        private const val OTHER = "0000000000002"
        private const val FIRST = "0000000000003"
        private const val SECOND = "0000000000004"
    }
}
