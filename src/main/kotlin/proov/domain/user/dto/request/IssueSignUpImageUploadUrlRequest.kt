package proov.domain.user.dto.request

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Positive
import jakarta.validation.constraints.Size
import proov.domain.s3.dto.command.IssueImageUploadUrlCommand
import proov.domain.user.dto.command.IssueSignUpImageUploadUrlCommand
import proov.domain.user.enums.SocialProvider
import proov.global.common.extension.ofIgnoreCase
import proov.global.common.validation.ValidEnum

// 가입할 소셜 계정을 증명한 후에만 직접 업로드 주소를 발급한다. 토큰이 문자열 표현에 남지 않게 일반 클래스로 둔다.
class IssueSignUpImageUploadUrlRequest(
    @field:NotBlank
    @field:ValidEnum(SocialProvider::class)
    val provider: String,

    @field:NotBlank
    @field:Size(max = 16_384)
    val idToken: String,

    @field:NotBlank
    @field:Size(max = 128)
    val loginToken: String,

    @field:Schema(description = "가입 프로필 사진의 MIME 형식. image/jpeg 또는 image/png")
    @field:NotBlank
    val contentType: String,

    @field:Schema(description = "사진 파일의 바이트 수. 1 이상 10,000,000 이하")
    @field:Positive
    val contentLength: Long,
) {
    fun toCommand(): IssueSignUpImageUploadUrlCommand {
        return IssueSignUpImageUploadUrlCommand.of(
            provider = ofIgnoreCase<SocialProvider>(provider),
            idToken = idToken,
            loginToken = loginToken,
            upload = IssueImageUploadUrlCommand.of(contentType, contentLength),
        )
    }
}
