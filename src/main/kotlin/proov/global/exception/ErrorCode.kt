package proov.global.exception

import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode

enum class ErrorCode(
    override val status: HttpStatus,
    override val message: String,
) : BaseErrorCode {
    // 400 Bad Request
    INVALID_INPUT(HttpStatus.BAD_REQUEST, "입력값이 올바르지 않습니다."),
    NICKNAME_LENGTH(HttpStatus.BAD_REQUEST, "닉네임은 1자 이상 15자까지 쓸 수 있어요"),
    NICKNAME_INVALID_CHAR(HttpStatus.BAD_REQUEST, "사용할 수 없는 문자가 포함되어 있어요"),
    NICKNAME_BLOCKED(HttpStatus.BAD_REQUEST, "사용할 수 없는 닉네임이에요"),
    WITHDRAWAL_CONFIRMATION_REQUIRED(HttpStatus.BAD_REQUEST, "탈퇴 안내 내용을 확인해 주세요"),
    WITHDRAWAL_DETAIL_INVALID(HttpStatus.BAD_REQUEST, "기타 사유는 1자 이상 300자까지 입력해 주세요"),

    // 401 Unauthorized
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "인증이 필요합니다."),
    EXPIRED_TOKEN(HttpStatus.UNAUTHORIZED, "토큰이 만료되었습니다."),
    INVALID_TOKEN(HttpStatus.UNAUTHORIZED, "유효하지 않은 토큰입니다."),
    INVALID_ID_TOKEN(HttpStatus.UNAUTHORIZED, "소셜 로그인 정보가 올바르지 않습니다."),
    LOGIN_CHALLENGE_INVALID(HttpStatus.UNAUTHORIZED, "로그인 시간이 지났어요. 다시 로그인해 주세요"),
    SIGNUP_TOKEN_INVALID(HttpStatus.UNAUTHORIZED, "가입 시간이 지났어요. 다시 로그인해 주세요"),
    REFRESH_TOKEN_INVALID(HttpStatus.UNAUTHORIZED, "로그인이 만료됐어요. 다시 로그인해 주세요"),
    REFRESH_TOKEN_REUSED(HttpStatus.UNAUTHORIZED, "보안을 위해 로그아웃됐어요. 다시 로그인해 주세요"),

    // 403 Forbidden
    FORBIDDEN(HttpStatus.FORBIDDEN, "접근 권한이 없습니다."),

    // 404 Not Found
    RESOURCE_NOT_FOUND(HttpStatus.NOT_FOUND, "요청한 리소스를 찾을 수 없습니다."),
    SIGNUP_REQUIRED(HttpStatus.NOT_FOUND, "가입되지 않은 계정입니다."),

    // 405 Method Not Allowed
    METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "지원하지 않는 HTTP 메서드입니다."),

    // 406 Not Acceptable
    NOT_ACCEPTABLE(HttpStatus.NOT_ACCEPTABLE, "지원하지 않는 응답 형식입니다."),

    // 409 Conflict
    CONFLICT(HttpStatus.CONFLICT, "요청이 현재 상태와 충돌합니다."),
    NICKNAME_TAKEN(HttpStatus.CONFLICT, "이미 사용 중인 닉네임이에요"),
    ALREADY_SIGNED_UP(HttpStatus.CONFLICT, "이미 가입된 계정이에요. 로그인해 주세요"),
    WITHDRAWAL_PENDING(HttpStatus.CONFLICT, "이전 계정의 연결을 해제하고 있어요. 잠시 후 다시 로그인해 주세요"),
    REFRESH_TOKEN_RACE(HttpStatus.CONFLICT, "토큰이 이미 갱신됐어요. 최신 토큰으로 다시 시도해 주세요"),

    // 413 Payload Too Large
    PAYLOAD_TOO_LARGE(HttpStatus.PAYLOAD_TOO_LARGE, "요청 크기가 너무 큽니다."),

    // 415 Unsupported Media Type
    UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "지원하지 않는 요청 형식입니다."),

    // 500 Internal Server Error
    INTERNAL_SERVER_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "서버 내부 오류가 발생했습니다."),

    // 503 Service Unavailable
    SERVICE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "잠시 후 다시 시도해 주세요."),
    SOCIAL_LOGIN_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "소셜 로그인 서비스에 연결할 수 없습니다. 잠시 후 다시 시도해 주세요."),
    AUTH_STORAGE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "인증 서비스에 잠시 문제가 있어요. 다시 시도해 주세요"),
    ;

    override val code: String get() = name

    companion object {
        fun from(status: HttpStatusCode): BaseErrorCode =
            entries.firstOrNull { it.status.value() == status.value() }
                ?: object : BaseErrorCode {
                    override val status = status
                    override val code = "HTTP_${status.value()}"
                    override val message =
                        if (status.is4xxClientError) "요청을 처리할 수 없습니다." else INTERNAL_SERVER_ERROR.message
                }
    }
}
