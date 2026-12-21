package proov.domain.s3.scheduler

import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import proov.domain.s3.component.ImageStorage
import proov.domain.s3.service.S3Service
import proov.global.exception.CustomException
import java.time.Clock

@Component
class ImageCleanupScheduler(
    private val s3Service: S3Service,
    private val imageStorage: ImageStorage,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // 쓰이지 않는 사진의 S3 객체와 기록을 주기적으로 지우는 백그라운드 작업이다.
    // 대상은 발급 후 24시간 동안 연결되지 않은 사진, 대상에서 분리된 사진, 업로드 검증에 실패한 사진이며 한 번에 설정한 개수만 처리한다.
    // 업로드 주소가 아직 유효한 사진은 앱이 다시 올릴 수 있어 주소가 만료된 뒤에 지운다.
    // 정리 대상 확정 → S3 삭제 → 행 삭제 순서로 진행하고, S3로 요청을 보내는 동안에는 트랜잭션과 행 잠금을 잡지 않는다.
    // 여러 서버가 같은 배치를 동시에 처리해도 S3 삭제와 행 삭제는 다시 실행해도 결과가 같아 서로 잠그지 않는다.
    @Scheduled(
        fixedDelayString = "\${proov.s3.cleanup-delay}",
        initialDelayString = "\${proov.s3.cleanup-delay}",
    )
    fun deleteDiscardedImages() {
        val discardedImages = s3Service.discardExpiredImages(clock.instant())
        if (discardedImages.isEmpty()) {
            return
        }

        // S3 삭제가 실패하면 행을 그대로 둔다. 정리 대상 상태로 남아 있어 다음 주기에 다시 시도한다.
        val imageKeys = discardedImages.map { it.objectKey() }
        val deletedImageKeys = try {
            imageStorage.deleteObjects(imageKeys)
        } catch (exception: CustomException) {
            log.warn("[{}] 사진 {}건의 S3 삭제에 실패해 다음 주기에 다시 시도합니다.", exception.errorCode.code, discardedImages.size)

            return
        }

        // 일부 객체만 지워졌으면 지워진 사진의 행만 지운다.
        val deletedImageIds = discardedImages.filter { it.objectKey() in deletedImageKeys }.map { it.id }
        s3Service.deleteImages(deletedImageIds)
    }
}
