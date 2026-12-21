package proov.domain.s3.facade

import org.springframework.stereotype.Component
import org.springframework.web.multipart.MultipartFile
import proov.domain.s3.dto.command.IssueImageUploadUrlCommand
import proov.domain.s3.dto.response.ImageUploadResponse
import proov.domain.s3.dto.response.ImageUploadUrlResponse
import proov.domain.s3.service.S3Service
import proov.domain.user.service.UserService
import java.time.Clock

// 회원 확인과 사진 업로드를 연결한다. DB에 쓰는 값이 없어 트랜잭션을 열지 않는다.
@Component
class S3Facade(
    private val userService: UserService,
    private val s3Service: S3Service,
    private val clock: Clock,
) {
    fun uploadImage(
        userId: String,
        file: MultipartFile,
    ): ImageUploadResponse {
        // 탈퇴했거나 없는 회원의 토큰으로는 사진을 저장하지 않는다.
        userService.getById(userId)

        return s3Service.uploadImage(userId, file)
    }

    fun issueImageUploadUrl(
        userId: String,
        command: IssueImageUploadUrlCommand,
    ): ImageUploadUrlResponse {
        // 만료 안내의 기준 시각이다. 회원 조회와 서명보다 먼저 한 번만 읽어 실제 주소의 만료보다 늦어지지 않게 한다.
        val requestedAt = clock.instant()

        // 탈퇴했거나 없는 회원의 토큰으로는 업로드 주소를 만들지 않는다.
        userService.getById(userId)

        return s3Service.issueImageUploadUrl(userId, command, requestedAt)
    }
}
