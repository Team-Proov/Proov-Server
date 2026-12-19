package proov.domain.s3.service

import org.springframework.data.domain.Limit
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.s3.entity.StoredPhoto
import proov.domain.s3.enums.PhotoStatus
import proov.domain.s3.repository.StoredPhotoRepository
import proov.global.config.S3Properties
import java.time.Instant

// 정리 작업의 DB 구간만 맡는다. S3 삭제는 두 트랜잭션 사이에서 스케줄러가 호출한다.
@Service
class PhotoCleanupService(
    private val storedPhotoRepository: StoredPhotoRepository,
    private val properties: S3Properties,
) {
    // 보존 기한이 지난 미첨부 사진을 정리 대상으로 확정하고, 지울 사진 한 배치를 읽는다.
    // 정리 대상은 다시 쓸 수 없는 상태라서 이 트랜잭션이 끝난 뒤 잠금 없이 S3 객체를 지워도 연결된 사진을 건드리지 않는다.
    @Transactional
    fun discardExpiredPhotos(
        now: Instant,
    ): List<StoredPhoto> {
        val issuedBefore = now.minus(StoredPhoto.UNATTACHED_RETENTION)
        storedPhotoRepository.discardUnattachedIssuedBefore(issuedBefore, now, PhotoStatus.DISCARDED)
        val batchLimit = Limit.of(properties.cleanupBatchSize)

        return storedPhotoRepository.findByStatusOrderById(PhotoStatus.DISCARDED, batchLimit)
    }

    // S3 객체를 지운 사진의 행만 지운다. 다른 서버가 같은 행을 먼저 지웠어도 결과는 같다.
    @Transactional
    fun deletePhotos(
        photoIds: List<String>,
    ) {
        storedPhotoRepository.deleteAllByIdInBatch(photoIds)
    }
}
