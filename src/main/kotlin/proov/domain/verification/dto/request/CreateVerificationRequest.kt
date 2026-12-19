package proov.domain.verification.dto.request

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import proov.domain.verification.dto.command.CreateVerificationCommand
import proov.domain.verification.entity.Verification
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

data class CreateVerificationRequest(
    @field:Schema(description = "글 인증 내용. 앞뒤 공백을 뺀 15~300자이며 이모지도 한 글자로 센다")
    @field:NotBlank
    val content: String,
) {
    fun toCommand(
        promiseId: String,
    ): CreateVerificationCommand {
        // 저장할 때와 같이 앞뒤 공백을 뺀 내용으로 길이를 센다. 이모지처럼 UTF-16 두 칸을 쓰는 문자도 한 글자다.
        val trimmedContent = content.trim()
        val contentLength = trimmedContent.codePointCount(0, trimmedContent.length)
        if (contentLength !in Verification.MIN_CONTENT_LENGTH..Verification.MAX_CONTENT_LENGTH) {
            throw CustomException(ErrorCode.INVALID_INPUT)
        }

        return CreateVerificationCommand(promiseId, trimmedContent)
    }
}
