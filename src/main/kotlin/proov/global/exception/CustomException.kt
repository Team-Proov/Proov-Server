package proov.global.exception

class CustomException(
    val errorCode: BaseErrorCode,
    detail: String? = null,
    cause: Throwable? = null,
    // 오류 화면 갱신에 필요한 공개 데이터만 전달한다. 내부 상세 메시지와 원인 예외는 응답에 노출하지 않는다.
    val data: Any? = null,
) : RuntimeException(detail ?: errorCode.message, cause)
