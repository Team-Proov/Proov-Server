package proov.domain.s3.scheduler

import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import proov.domain.s3.component.ImageStorage
import proov.domain.s3.service.S3Service
import proov.global.config.S3Properties
import proov.global.exception.CustomException
import java.time.Clock
import java.time.Duration

// 미첨부 기한이 지났거나 분리된 사진을 DB와 S3에서 한 배치씩 정리한다.
@Component
class ImageCleanupScheduler(
    private val s3Service: S3Service,
    private val imageStorage: ImageStorage,
    private val properties: S3Properties,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // 쓰이지 않는 사진의 S3 객체와 기록을 주기적으로 지우는 백그라운드 작업이다.
    // 대상은 발급 후 24시간 동안 연결되지 않은 사진, 대상에서 분리된 사진, 업로드 검증에 실패한 사진이며 설정한 개수씩 배치로 처리한다.
    // 업로드 주소가 아직 유효한 사진은 앱이 다시 올릴 수 있어 주소가 만료된 뒤에 지운다.
    // 정리 대상 확정 → S3 삭제 → 행 삭제 순서로 진행하고, S3로 요청을 보내는 동안에는 트랜잭션과 행 잠금을 잡지 않는다.
    // 여러 서버가 같은 배치를 동시에 처리해도 S3 삭제와 행 삭제는 다시 실행해도 결과가 같아 서로 잠그지 않는다.
    // 배치가 가득 차면 남은 사진이 더 있을 수 있어 같은 주기에 다음 배치를 이어서 처리한다. 한 주기가 다른 주기 작업과
    // 서버 종료를 오래 막지 않도록 시작 후 1분이 지나면 남은 사진은 다음 주기에 넘긴다.
    @Scheduled(
        fixedDelayString = "\${proov.s3.cleanup-delay}",
        initialDelayString = "\${proov.s3.cleanup-delay}",
    )
    fun deleteDiscardedImages() {
        val runDeadline = clock.instant().plus(MAX_RUN_DURATION)
        var afterId: String? = null
        do {
            afterId = deleteDiscardedImageBatch(afterId)
        } while (afterId != null && clock.instant().isBefore(runDeadline))
    }

    // 한 배치가 가득 차면 다음 조회의 기준 ID를 반환한다. 실행할 때마다 첫 ID부터 시작해 지난 실패도 다시 처리한다.
    private fun deleteDiscardedImageBatch(
        afterId: String?,
    ): String? {
        val discardedImages = s3Service.discardExpiredImages(clock.instant(), afterId)
        if (discardedImages.isEmpty()) {
            return null
        }

        // 요청 전체가 실패하면 S3 호출을 멈추고 다음 실행에 다시 시도한다.
        val imageKeys = discardedImages.map { it.objectKey() }
        val deletedImageKeys = try {
            imageStorage.deleteObjects(imageKeys)
        } catch (exception: CustomException) {
            log.warn("[{}] 사진 {}건의 S3 삭제에 실패해 다음 주기에 다시 시도합니다.", exception.errorCode.code, discardedImages.size)

            return null
        }

        // 일부 키만 거절된 경우 성공한 행만 지운다. 첫 배치가 모두 거절돼도 뒤의 사진까지 계속 처리한다.
        val deletedImageIds = discardedImages.filter { it.objectKey() in deletedImageKeys }.map { it.id }
        if (deletedImageIds.isNotEmpty()) {
            s3Service.deleteImages(deletedImageIds)
        }

        return if (discardedImages.size == properties.cleanupBatchSize) discardedImages.last().id else null
    }

    companion object {
        // 한 주기에 배치를 이어서 처리하는 시간의 상한이다.
        private val MAX_RUN_DURATION = Duration.ofMinutes(1)
    }
}
