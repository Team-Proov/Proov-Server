package proov.domain.s3.dto.command

import proov.domain.s3.enums.ImageContentType
import proov.domain.s3.policy.ImageUploadPolicy
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

// 가입 전과 가입 후에 같은 사진 규칙을 적용한다. 유효하지 않은 요청은 회원 조회나 외부 소셜 인증 전에 거절한다.
class IssueImageUploadUrlCommand private constructor(
    val contentType: ImageContentType,
    val contentLength: Long,
) {
    companion object {
        fun of(
            contentType: String,
            contentLength: Long,
        ): IssueImageUploadUrlCommand {
            // 형식과 용량이 모두 잘못되면 앱에 지원하는 형식을 먼저 안내한다.
            val imageContentType = ImageContentType.fromMimeType(contentType)
                ?: throw CustomException(ErrorCode.IMAGE_TYPE_NOT_SUPPORTED)
            if (contentLength > ImageUploadPolicy.MAX_SIZE_BYTES) {
                throw CustomException(ErrorCode.IMAGE_SIZE_EXCEEDED)
            }

            return IssueImageUploadUrlCommand(imageContentType, contentLength)
        }
    }
}
