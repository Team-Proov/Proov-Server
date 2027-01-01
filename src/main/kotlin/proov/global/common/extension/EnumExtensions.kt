package proov.global.common.extension

import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import kotlin.enums.enumEntries

// 요청의 필수 enum 값을 변환한다. 실패 원인은 공통 입력 오류로 넘기고 응답은 예외 핸들러가 만든다.
inline fun <reified T : Enum<T>> ofIgnoreCase(
    value: String?,
): T {
    return ofIgnoreCaseOrNull<T>(value) ?: throw CustomException(ErrorCode.INVALID_INPUT)
}

// 선택값은 호출부가 기본값이나 오류 정책을 정할 수 있도록 일치하지 않으면 null을 반환한다.
inline fun <reified T : Enum<T>> ofIgnoreCaseOrNull(
    value: String?,
): T? {
    return enumEntries<T>().firstOrNull {
        it.name.equals(
            value,
            ignoreCase = true,
        )
    }
}
