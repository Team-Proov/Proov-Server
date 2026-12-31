package proov.domain.s3.dto.request

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Positive
import proov.domain.s3.dto.command.IssueImageUploadUrlCommand

// 형식과 10MB 상한은 가입 사진과 같은 커맨드에서 검사해 앱이 오류별로 다른 안내를 보여 줄 수 있게 한다.
data class IssueImageUploadUrlRequest(
    @field:Schema(description = "올릴 사진의 MIME 형식. image/jpeg 또는 image/png")
    @field:NotBlank
    val contentType: String,

    @field:Schema(description = "올릴 파일의 바이트 수. 1 이상 10,000,000 이하")
    @field:Positive
    val contentLength: Long,
) {
    fun toCommand(): IssueImageUploadUrlCommand {
        return IssueImageUploadUrlCommand.of(contentType, contentLength)
    }
}
