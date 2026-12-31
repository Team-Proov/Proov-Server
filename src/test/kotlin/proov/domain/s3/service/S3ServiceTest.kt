package proov.domain.s3.service

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import jakarta.persistence.LockModeType
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.TestPropertySource
import org.springframework.transaction.IllegalTransactionStateException
import org.springframework.transaction.support.TransactionTemplate
import proov.common.IntegrationSpec
import proov.common.countStatements
import proov.config.AdjustableClock
import proov.config.AdjustableClockConfig
import proov.config.FakeS3Config
import proov.domain.s3.entity.Image
import proov.domain.s3.enums.ImageContentType
import proov.domain.s3.enums.ImageTargetType
import proov.fixtures.DatabaseFixture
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
    private val fixture = DatabaseFixture(transaction, entityManager, clock)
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
                val imageId = fixture.saveImage(uploaderId)

                shouldThrow<IllegalTransactionStateException> {
                    s3Service.attachImage(uploaderId, imageId, ImageTargetType.VERIFICATION, firstTargetId)
                }
                targetIdOf(imageId) shouldBe null
            }

            test("없는 사진과 다른 회원이 올린 사진은 같은 IMAGE_NOT_FOUND로, 완료 확인 전 사진은 IMAGE_NOT_UPLOADED로 거절한다") {
                val imageId = fixture.saveImage(uploaderId)
                val pendingId = fixture.saveImage(uploaderId, uploaded = false)

                attachError(uploaderId, "not-tsid", firstTargetId) shouldBe ErrorCode.IMAGE_NOT_FOUND
                attachError(otherUserId, imageId, firstTargetId) shouldBe ErrorCode.IMAGE_NOT_FOUND
                attachError(uploaderId, pendingId, firstTargetId) shouldBe ErrorCode.IMAGE_NOT_UPLOADED
                targetIdOf(imageId) shouldBe null
            }

            test("같은 대상에 다시 연결하면 성공하고 다른 대상이나 다른 종류로는 IMAGE_ALREADY_ATTACHED로 거절한다") {
                val imageId = fixture.saveImage(uploaderId)

                attachError(uploaderId, imageId, firstTargetId) shouldBe null
                attachError(uploaderId, imageId, firstTargetId) shouldBe null
                attachError(uploaderId, imageId, secondTargetId) shouldBe ErrorCode.IMAGE_ALREADY_ATTACHED
                attachError(uploaderId, imageId, firstTargetId, ImageTargetType.PROFILE) shouldBe ErrorCode.IMAGE_ALREADY_ATTACHED
                targetIdOf(imageId) shouldBe firstTargetId
            }

            test("발급 후 24시간이 되기 직전까지 연결할 수 있고, 연결한 사진은 기한이 지나도 같은 대상의 재요청에 성공한다") {
                val attachedId = fixture.saveImage(uploaderId)
                val expiredId = fixture.saveImage(uploaderId)

                clock.advance(Duration.ofHours(24).minusNanos(1_000))
                attachError(uploaderId, attachedId, firstTargetId) shouldBe null

                clock.advance(Duration.ofNanos(1_000))
                attachError(uploaderId, expiredId, secondTargetId) shouldBe ErrorCode.IMAGE_NOT_FOUND
                attachError(uploaderId, attachedId, firstTargetId) shouldBe null
            }

            test("사진 잠금을 기다리다 미첨부 기한이 지나면 연결하지 않는다") {
                val imageId = fixture.saveImage(uploaderId)
                clock.advance(Duration.ofHours(24).minusNanos(1_000))
                val executor = Executors.newSingleThreadExecutor()
                try {
                    val attempt = transaction.execute {
                        entityManager.find(Image::class.java, imageId, LockModeType.PESSIMISTIC_WRITE)
                        val waiting = executor.submit(Callable { attachError(uploaderId, imageId, firstTargetId) })

                        // 실제로 사진 잠금에서 대기하는 것을 확인한 뒤 기한에 도달시키고 잠금을 푼다.
                        awaitImageLockWaiter()
                        clock.advance(Duration.ofNanos(1_000))

                        waiting
                    }!!

                    attempt.get(10, TimeUnit.SECONDS) shouldBe ErrorCode.IMAGE_NOT_FOUND
                    targetIdOf(imageId) shouldBe null
                } finally {
                    executor.shutdownNow()
                }
            }

            test("같은 사진을 서로 다른 대상에 동시에 연결하면 한 요청만 성공한다") {
                val imageId = fixture.saveImage(uploaderId)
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
                val imageId = fixture.saveImage(uploaderId)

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
                val firstId = fixture.saveImage(uploaderId)
                val secondId = fixture.saveImage(uploaderId)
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
                s3Service.getImageByTarget(ImageTargetType.PROFILE, uploaderId)?.imageId shouldBe secondId
            }

            test("분리한 사진은 조회되지 않고 다시 연결할 수도 없으며 다른 대상의 사진은 그대로 둔다") {
                val detachedId = fixture.saveImage(uploaderId)
                val keptId = fixture.saveImage(uploaderId)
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

        context("getImagesByTargetTypes") {
            test("두 종류의 사진을 한 번만 조회하고 같은 ID라도 종류별 요청 대상만 반환한다") {
                val profileId = fixture.saveAttachedImage(uploaderId, ImageTargetType.PROFILE, firstTargetId)
                val verificationId = fixture.saveAttachedImage(uploaderId, ImageTargetType.VERIFICATION, firstTargetId)
                fixture.saveAttachedImage(uploaderId, ImageTargetType.PROFILE, secondTargetId)

                entityManager.countStatements {
                    val images = s3Service.getImagesByTargetTypes(
                        ImageTargetType.PROFILE,
                        listOf(firstTargetId),
                        ImageTargetType.VERIFICATION,
                        listOf(firstTargetId, secondTargetId),
                    )

                    images.getValue(ImageTargetType.PROFILE).keys shouldBe setOf(firstTargetId)
                    images.getValue(ImageTargetType.PROFILE).getValue(firstTargetId).imageId shouldBe profileId
                    images.getValue(ImageTargetType.VERIFICATION).getValue(firstTargetId).imageId shouldBe verificationId
                } shouldBe 1L
            }

            test("한쪽에만 대상이 있으면 한 번 조회하고 모두 비어 있으면 조회하지 않는다") {
                fixture.saveAttachedImage(uploaderId, ImageTargetType.PROFILE, firstTargetId)

                entityManager.countStatements {
                    val images = s3Service.getImagesByTargetTypes(
                        ImageTargetType.VERIFICATION,
                        emptyList(),
                        ImageTargetType.PROFILE,
                        listOf(firstTargetId),
                    )
                    images.keys shouldBe setOf(ImageTargetType.PROFILE)
                } shouldBe 1L

                entityManager.countStatements {
                    val images = s3Service.getImagesByTargetTypes(
                        ImageTargetType.PROFILE,
                        emptyList(),
                        ImageTargetType.VERIFICATION,
                        emptyList(),
                    )
                    images.isEmpty() shouldBe true
                } shouldBe 0L
            }
        }

        context("getImagesByTargets") {
            test("여러 대상의 사진을 대상 ID로 찾을 수 있게 돌려주고 5분 동안 유효한 조회 주소를 붙인다") {
                val firstId = fixture.saveAttachedImage(uploaderId, ImageTargetType.VERIFICATION, firstTargetId)
                val secondId = fixture.saveImage(uploaderId, contentType = ImageContentType.PNG)
                attachError(uploaderId, secondId, secondTargetId) shouldBe null
                fixture.saveAttachedImage(uploaderId, ImageTargetType.PROFILE, firstTargetId)

                val images = s3Service.getImagesByTargets(ImageTargetType.VERIFICATION, listOf(firstTargetId, secondTargetId, "0000000000099"))

                images.keys shouldBe setOf(firstTargetId, secondTargetId)
                images.getValue(firstTargetId).imageId shouldBe firstId
                images.getValue(secondTargetId).imageId shouldBe secondId
                val viewUrl = URI.create(images.getValue(secondTargetId).url)
                viewUrl.host shouldBe "proov-test-images.s3.ap-northeast-2.amazonaws.com"
                viewUrl.path shouldBe "/images/$uploaderId/$secondId.png"
                viewUrl.query.contains("X-Amz-Expires=300") shouldBe true
                viewUrl.query.contains("X-Amz-SignedHeaders=host") shouldBe true
            }

            test("대상이 없거나 연결된 사진이 없으면 빈 결과를 준다") {
                fixture.saveImage(uploaderId)

                s3Service.getImagesByTargets(ImageTargetType.PROFILE, emptyList()) shouldBe emptyMap()
                s3Service.getImageByTarget(ImageTargetType.PROFILE, uploaderId) shouldBe null
            }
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

    // 현재 트랜잭션이 잠근 사진을 다른 트랜잭션이 기다리는지 PostgreSQL에서 확인한다.
    private fun awaitImageLockWaiter() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            val waiting = database.queryForObject(
                "select exists (select 1 from pg_locks where not granted and pg_backend_pid() = any(pg_blocking_pids(pid)))",
                Boolean::class.java,
            )
            if (waiting == true) {
                return
            }
            Thread.sleep(10)
        }
        error("사진 연결 요청이 잠금 대기 상태에 진입하지 않았습니다.")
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
