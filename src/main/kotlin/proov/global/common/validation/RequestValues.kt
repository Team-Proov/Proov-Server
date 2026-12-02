package proov.global.common.validation

import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

// nullable 요청값을 !! 없이 변환한다. MVC 밖에서 DTO를 변환해도 잘못된 입력을 같은 예외로 전달한다.
fun String?.requireText(): String {
    return this?.takeIf { it.isNotBlank() } ?: throw CustomException(ErrorCode.INVALID_INPUT)
}
