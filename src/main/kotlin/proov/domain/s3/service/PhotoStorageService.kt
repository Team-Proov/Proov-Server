package proov.domain.s3.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.s3.entity.StoredPhoto
import proov.domain.s3.repository.StoredPhotoRepository
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock
import java.time.Duration
import java.util.UUID

@Service
class PhotoStorageService(
    private val repository: StoredPhotoRepository,
    private val clock: Clock,
) {
    // S3 전송 전에 청소할 행을 커밋해, 전송이나 응답이 유실되어도 객체를 찾을 수 있게 한다.
    @Transactional
    fun reserve(
        ownerId: String,
    ): UUID {
        val expiresAt = clock.instant().plus(UPLOAD_LIFETIME)
        val photo = StoredPhoto.reserve(ownerId, expiresAt)

        return repository.save(photo).id
    }

    @Transactional
    fun markUploaded(
        ownerId: String,
        photoId: UUID,
    ) {
        val photo = repository.findOwnedForUpdate(ownerId, photoId)
            ?: throw CustomException(ErrorCode.SERVICE_UNAVAILABLE)
        if (photo.deleting) {
            throw CustomException(ErrorCode.SERVICE_UNAVAILABLE)
        }
        photo.markReady()
    }

    @Transactional
    fun claimExpired(): List<StoredPhoto> {
        val now = clock.instant()
        val photos = repository.findExpiredForUpdate(now)
        for (photo in photos) {
            photo.scheduleDeletion(now.plus(DELETE_RETRY))
        }

        return photos
    }

    @Transactional
    fun completeDeletion(
        photoId: UUID,
    ) {
        repository.deleteClaimed(photoId)
    }

    companion object {
        private val UPLOAD_LIFETIME = Duration.ofDays(1)
        private val DELETE_RETRY = Duration.ofMinutes(5)
    }
}
