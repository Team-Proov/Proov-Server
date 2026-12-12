package proov.global.exception

class CustomException(
    val errorCode: BaseErrorCode,
    detail: String? = null,
    cause: Throwable? = null,
    // 오류 응답에 함께 전달할 선택적인 부가 데이터다.
    val data: Any? = null,
) : RuntimeException(detail ?: errorCode.message, cause)
