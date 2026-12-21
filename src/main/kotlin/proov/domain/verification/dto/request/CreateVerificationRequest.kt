package proov.domain.verification.dto.request

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.verification.dto.command.CreateVerificationCommand
import proov.domain.verification.entity.Verification
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

// 공약에서 선택한 인증 방식에 맞춰 글만, 사진만 또는 둘 다 보낸다.
data class CreateVerificationRequest(
    @field:Schema(description = "글 인증 내용. 앞뒤 공백을 뺀 15~300자이며 이모지도 한 글자로 센다. 사진만 선택한 공약에서는 보내지 않는다")
    val content: String? = null,

    @field:Schema(description = "업로드 완료 확인을 마친 사진 ID. 글만 선택한 공약에서는 보내지 않는다")
    val imageId: String? = null,
) {
    fun toCommand(
        promiseId: String,
    ): CreateVerificationCommand {
        // 글과 사진을 모두 보내지 않은 요청은 어떤 공약에서도 인증이 될 수 없다.
        if (content == null && imageId == null) {
            throw CustomException(ErrorCode.INVALID_INPUT)
        }

        // 빈 사진 ID는 없는 사진이 아니라 잘못 만든 요청이다. 사진을 찾기 전에 입력 오류로 거절한다.
        if (imageId != null && imageId.isBlank()) {
            throw CustomException(ErrorCode.INVALID_INPUT)
        }

        // 저장할 때와 같이 앞뒤 공백을 뺀 내용으로 길이를 센다. 이모지처럼 UTF-16 두 칸을 쓰는 문자도 한 글자다.
        val trimmedContent = content?.trim()
        if (trimmedContent != null) {
            val contentLength = trimmedContent.codePointCount(0, trimmedContent.length)
            if (contentLength !in Verification.MIN_CONTENT_LENGTH..Verification.MAX_CONTENT_LENGTH) {
                throw CustomException(ErrorCode.INVALID_INPUT)
            }
        }

        return CreateVerificationCommand.of(promiseId, trimmedContent, imageId)
    }
}
