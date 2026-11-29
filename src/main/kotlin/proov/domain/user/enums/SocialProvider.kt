package proov.domain.user.enums

import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

enum class SocialProvider {
    APPLE,
    KAKAO,
    GOOGLE,
    ;

    companion object {
        fun ofIgnoreCase(
            value: String?,
        ): SocialProvider {
            return ofIgnoreCaseOrNull(value)
                ?: throw CustomException(ErrorCode.INVALID_INPUT)
        }

        fun ofIgnoreCaseOrNull(
            value: String?,
        ): SocialProvider? {
            return entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
        }
    }
}
