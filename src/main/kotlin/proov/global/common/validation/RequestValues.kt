package proov.global.common.validation

import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

fun String?.requireText(): String {
    return this?.takeIf { it.isNotBlank() } ?: throw CustomException(ErrorCode.INVALID_INPUT)
}
