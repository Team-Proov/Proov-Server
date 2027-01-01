package proov.domain.s3.dto.request

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Positive
import proov.domain.s3.dto.command.IssueImageUploadUrlCommand

// 허용 형식과 10MB 상한은 앱이 안내 문구를 구분하도록 입력 검증이 아닌 서비스의 전용 오류 코드로 응답한다.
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
