package proov.domain.s3.facade

import org.springframework.stereotype.Component
import org.springframework.web.multipart.MultipartFile
import proov.domain.s3.dto.command.IssuePhotoUploadUrlCommand
import proov.domain.s3.dto.response.PhotoUploadResponse
import proov.domain.s3.dto.response.PhotoUploadUrlResponse
import proov.domain.s3.service.PhotoUploadService
import proov.domain.user.service.UserService
import java.time.Clock

// 회원 확인과 사진 업로드를 연결한다. DB에 쓰는 값이 없어 트랜잭션을 열지 않는다.
@Component
class PhotoFacade(
    private val userService: UserService,
    private val photoUploadService: PhotoUploadService,
    private val clock: Clock,
) {
    fun uploadPhoto(
        userId: String,
        file: MultipartFile,
    ): PhotoUploadResponse {
        // 탈퇴했거나 없는 회원의 토큰으로는 사진을 저장하지 않는다.
        userService.getById(userId)

        return photoUploadService.uploadPhoto(userId, file)
    }

    fun issueUploadUrl(
        userId: String,
        command: IssuePhotoUploadUrlCommand,
    ): PhotoUploadUrlResponse {
        // 만료 안내의 기준 시각이다. 회원 조회와 서명보다 먼저 한 번만 읽어 실제 주소의 만료보다 늦어지지 않게 한다.
        val requestedAt = clock.instant()

        // 탈퇴했거나 없는 회원의 토큰으로는 업로드 주소를 만들지 않는다.
        userService.getById(userId)

        return photoUploadService.issueUploadUrl(userId, command, requestedAt)
    }
}
