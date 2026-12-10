package proov.domain.s3.component

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import proov.domain.s3.service.PhotoStorageService
import proov.domain.s3.service.photoObjectKey
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.services.s3.S3Client

@Component
class PhotoCleanupScheduler(
    private val storage: PhotoStorageService,
    private val s3Client: S3Client,

    @param:Value("\${proov.s3.bucket:}") private val bucket: String,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(
        fixedDelayString = "\${proov.s3.cleanup-delay:5m}",
        initialDelayString = "\${proov.s3.cleanup-delay:5m}",
    )
    fun deleteExpiredPhotos() {
        if (bucket.isBlank()) {
            return
        }
        for (photo in storage.claimExpired()) {
            // 파일 삭제가 실패하면 DB 기록을 남겨 임대 만료 후 같은 비공개 키로 재시도한다.
            try {
                s3Client.deleteObject { it.bucket(bucket).key(photoObjectKey(photo.ownerId, photo.id)) }
            } catch (exception: SdkException) {
                log.warn("만료 사진 삭제를 재시도합니다. photoId={}", photo.id)
                continue
            }
            storage.completeDeletion(photo.id)
        }
    }
}
