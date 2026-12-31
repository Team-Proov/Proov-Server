package proov.domain.s3.facade

import org.springframework.stereotype.Component
import org.springframework.web.multipart.MultipartFile
import proov.domain.s3.component.ImageFileValidator
import proov.domain.s3.component.ImageStorage
import proov.domain.s3.dto.command.IssueImageUploadUrlCommand
import proov.domain.s3.dto.response.ImageUploadCompletedResponse
import proov.domain.s3.dto.response.ImageUploadResponse
import proov.domain.s3.dto.response.ImageUploadUrlResponse
import proov.domain.s3.enums.ImageStatus
import proov.domain.s3.service.S3Service
import proov.domain.user.service.UserService
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock
import java.time.temporal.ChronoUnit

// 회원 확인, 사진 기록과 S3 호출을 연결한다. S3로 요청을 보내거나 주소에 서명하는 구간은 DB 트랜잭션과 행 잠금 밖에 둔다.
@Component
class S3Facade(
    private val userService: UserService,
    private val s3Service: S3Service,
    private val imageStorage: ImageStorage,
    private val clock: Clock,
) {
    // 기록 예약, S3 전송, 완료 확정을 각각 따로 처리한다. 전송을 기다리는 동안 DB 커넥션을 잡지 않는다.
    fun uploadImage(
        userId: String,
        file: MultipartFile,
    ): ImageUploadResponse {
        val requestedAt = clock.instant().truncatedTo(ChronoUnit.MICROS)

        // 탈퇴했거나 없는 회원의 토큰으로는 사진을 저장하지 않는다.
        userService.getById(userId)

        // 형식과 크기가 정책에 맞고 실제로 디코딩되는 사진만 기록을 만든다.
        val contentType = ImageFileValidator.validate(file)
        val image = s3Service.reserveImage(userId, contentType, file.size, requestedAt)

        // 전송이 실패하면 대기 상태의 기록만 남고, 보존 기한이 지나면 정리 작업이 지운다.
        val imageKey = image.objectKey()
        imageStorage.upload(imageKey, contentType, file.size, file)

        // 직접 검증한 파일을 전송했으므로 S3에서 다시 읽을 필요가 없다.
        s3Service.completeImageUpload(
            userId,
            image.id,
            requestedAt,
            isValidImage = true,
        )

        return ImageUploadResponse.of(image.id, contentType, file.size)
    }

    // 기록 예약을 먼저 커밋하고 업로드 주소 서명은 트랜잭션 밖에서 한다. 서명 자체는 S3로 요청을 보내지 않지만
    // SDK 기본 자격증명 체인은 처음 쓸 때 실행 환경의 자격증명을 네트워크로 받아올 수 있어 DB 커넥션을 잡은 채 기다리지 않는다.
    fun issueImageUploadUrl(
        userId: String,
        command: IssueImageUploadUrlCommand,
    ): ImageUploadUrlResponse {
        // 만료 안내와 보존 기한의 기준 시각이다. 회원 조회와 서명보다 먼저 한 번만 읽는다.
        val requestedAt = clock.instant().truncatedTo(ChronoUnit.MICROS)

        // 탈퇴했거나 없는 회원의 토큰으로는 업로드 주소를 만들지 않는다.
        userService.getById(userId)

        // 서명이 실패하면 대기 상태의 기록만 남고, 보존 기한이 지나면 정리 작업이 지운다.
        val image = s3Service.reserveImage(userId, command.contentType, command.contentLength, requestedAt)
        val imageKey = image.objectKey()
        val presignedUpload = imageStorage.presignUpload(imageKey, image.contentType, image.sizeBytes, requestedAt)

        return ImageUploadUrlResponse.of(image.id, presignedUpload)
    }

    // 앱이 S3에 PUT을 마친 뒤 호출한다. 다른 도메인이 자기 트랜잭션 안에서 사진을 연결할 때 S3를 부르지 않도록 여기서 미리 확인해 둔다.
    fun completeImageUpload(
        userId: String,
        imageId: String,
    ): ImageUploadCompletedResponse {
        val requestedAt = clock.instant().truncatedTo(ChronoUnit.MICROS)
        userService.getById(userId)

        // 이미 확인이 끝난 사진의 재요청은 S3를 다시 부르지 않고 같은 응답을 준다.
        val image = s3Service.getOwnImage(userId, imageId, requestedAt)
        if (image.status == ImageStatus.UPLOADED) {
            return ImageUploadCompletedResponse.of(image.id)
        }

        // S3에서 실제 파일을 읽고 디코딩하는 동안에는 DB 커넥션과 행 잠금을 잡지 않는다.
        val imageKey = image.objectKey()
        val validationError = imageStorage.validateUploadedImage(imageKey, image.sizeBytes)

        // 파일 검증에 실패한 경우 정리 대상 표시를 먼저 커밋하고 원인별 오류를 반환한다.
        s3Service.completeImageUpload(
            userId,
            image.id,
            requestedAt,
            isValidImage = validationError == null,
        )
        if (validationError != null) {
            throw CustomException(validationError)
        }

        return ImageUploadCompletedResponse.of(image.id)
    }
}
