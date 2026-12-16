package proov.domain.s3.facade

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.multipart.MultipartFile
import proov.domain.s3.component.PhotoFileValidator
import proov.domain.s3.component.PhotoStorage
import proov.domain.s3.dto.command.IssuePhotoUploadUrlCommand
import proov.domain.s3.dto.response.PhotoUploadCompletedResponse
import proov.domain.s3.dto.response.PhotoUploadResponse
import proov.domain.s3.dto.response.PhotoUploadUrlResponse
import proov.domain.s3.enums.PhotoStatus
import proov.domain.s3.service.PhotoUploadService
import proov.domain.user.service.UserService
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock
import java.time.temporal.ChronoUnit

// 회원 확인, 사진 기록과 S3 호출을 연결한다. S3로 요청을 보내는 구간은 DB 트랜잭션과 행 잠금 밖에 둔다.
@Component
class PhotoFacade(
    private val userService: UserService,
    private val photoUploadService: PhotoUploadService,
    private val photoStorage: PhotoStorage,
    private val clock: Clock,
) {
    // 기록 예약, S3 전송, 완료 확정을 각각 따로 처리한다. 전송을 기다리는 동안 DB 커넥션을 잡지 않는다.
    fun uploadPhoto(
        userId: String,
        file: MultipartFile,
    ): PhotoUploadResponse {
        val requestedAt = clock.instant().truncatedTo(ChronoUnit.MICROS)

        // 탈퇴했거나 없는 회원의 토큰으로는 사진을 저장하지 않는다.
        userService.getById(userId)

        // 형식과 크기가 정책에 맞고 실제로 디코딩되는 사진만 기록을 만든다.
        val contentType = PhotoFileValidator.validate(file)
        val storedPhoto = photoUploadService.reservePhoto(userId, contentType, file.size, requestedAt)

        // 전송이 실패하면 대기 상태의 기록만 남고, 보존 기한이 지나면 정리 작업이 지운다.
        val photoKey = storedPhoto.objectKey()
        photoStorage.upload(photoKey, contentType, file.size, file)

        // 서버가 방금 보낸 크기 그대로 완료를 확정하므로 앱의 완료 확인 호출이 필요 없다.
        photoUploadService.completeUpload(userId, storedPhoto.id, file.size, requestedAt)

        return PhotoUploadResponse.of(storedPhoto.id, contentType, file.size)
    }

    // 하위 서비스는 기본 REQUIRED 전파로 이 트랜잭션에 참여한다. 서명은 S3로 요청을 보내지 않는다.
    @Transactional
    fun issueUploadUrl(
        userId: String,
        command: IssuePhotoUploadUrlCommand,
    ): PhotoUploadUrlResponse {
        // 만료 안내와 보존 기한의 기준 시각이다. 회원 조회와 서명보다 먼저 한 번만 읽는다.
        val requestedAt = clock.instant().truncatedTo(ChronoUnit.MICROS)

        // 탈퇴했거나 없는 회원의 토큰으로는 업로드 주소를 만들지 않는다.
        userService.getById(userId)

        return photoUploadService.issueUploadUrl(userId, command, requestedAt)
    }

    // 앱이 S3에 PUT을 마친 뒤 호출한다. 다른 도메인이 자기 트랜잭션 안에서 사진을 연결할 때 S3를 부르지 않도록 여기서 미리 확인해 둔다.
    fun completeUpload(
        userId: String,
        photoId: String,
    ): PhotoUploadCompletedResponse {
        val requestedAt = clock.instant().truncatedTo(ChronoUnit.MICROS)
        userService.getById(userId)

        // 이미 확인이 끝난 사진의 재요청은 S3를 다시 부르지 않고 같은 응답을 준다.
        val storedPhoto = photoUploadService.getOwnPhoto(userId, photoId, requestedAt)
        if (storedPhoto.status == PhotoStatus.UPLOADED) {
            return PhotoUploadCompletedResponse(storedPhoto.id)
        }

        // 트랜잭션과 행 잠금 없이 S3에 묻는다. 객체가 없으면 앱이 업로드를 끝내지 않은 것이다.
        val photoKey = storedPhoto.objectKey()
        val uploadedSizeBytes = photoStorage.findObjectSize(photoKey)
            ?: throw CustomException(ErrorCode.PHOTO_NOT_UPLOADED)

        // 짧은 트랜잭션으로 상태만 바꾼다. 정리 대상 표시가 커밋된 뒤에 오류를 던져야 표시가 롤백되지 않는다.
        val isAccepted = photoUploadService.completeUpload(userId, storedPhoto.id, uploadedSizeBytes, requestedAt)
        if (!isAccepted) {
            throw CustomException(ErrorCode.PHOTO_UPLOAD_INVALID)
        }

        return PhotoUploadCompletedResponse(storedPhoto.id)
    }
}
