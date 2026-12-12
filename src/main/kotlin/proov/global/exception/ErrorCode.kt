package proov.global.exception

import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode

enum class ErrorCode(
    override val status: HttpStatus,
    override val message: String,
) : BaseErrorCode {
    // 400 Bad Request
    INVALID_INPUT(HttpStatus.BAD_REQUEST, "입력값이 올바르지 않습니다."),
    NICKNAME_LENGTH(HttpStatus.BAD_REQUEST, "닉네임은 1~15자로 입력해 주세요."),
    NICKNAME_INVALID_CHAR(HttpStatus.BAD_REQUEST, "닉네임에 사용할 수 없는 문자가 있습니다."),
    NICKNAME_EMOJI_NOT_ALLOWED(HttpStatus.BAD_REQUEST, "닉네임에는 이모지를 사용할 수 없습니다."),

    // 401 Unauthorized
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "인증이 필요합니다."),
    EXPIRED_TOKEN(HttpStatus.UNAUTHORIZED, "토큰이 만료되었습니다."),
    INVALID_TOKEN(HttpStatus.UNAUTHORIZED, "유효하지 않은 토큰입니다."),
    INVALID_ID_TOKEN(HttpStatus.UNAUTHORIZED, "소셜 로그인 정보가 올바르지 않습니다."),
    REFRESH_TOKEN_INVALID(HttpStatus.UNAUTHORIZED, "유효하지 않은 재발급 토큰입니다."),
    REFRESH_TOKEN_REUSED(HttpStatus.UNAUTHORIZED, "재사용이 감지되어 로그인 세션을 종료했습니다."),

    // 403 Forbidden
    FORBIDDEN(HttpStatus.FORBIDDEN, "접근 권한이 없습니다."),
    GROUP_ACCESS_DENIED(HttpStatus.FORBIDDEN, "모임 참여 권한이 필요합니다."),
    GROUP_OWNER_REQUIRED(HttpStatus.FORBIDDEN, "모임장만 할 수 있는 작업입니다."),

    // 404 Not Found
    RESOURCE_NOT_FOUND(HttpStatus.NOT_FOUND, "요청한 리소스를 찾을 수 없습니다."),
    GROUP_NOT_FOUND(HttpStatus.NOT_FOUND, "모임을 찾을 수 없습니다."),
    GROUP_INVITE_CODE_NOT_FOUND(HttpStatus.NOT_FOUND, "초대 코드와 일치하는 모임을 찾을 수 없습니다. 코드를 다시 확인해 주세요."),

    // 405 Method Not Allowed
    METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "지원하지 않는 HTTP 메서드입니다."),

    // 406 Not Acceptable
    NOT_ACCEPTABLE(HttpStatus.NOT_ACCEPTABLE, "지원하지 않는 응답 형식입니다."),

    // 409 Conflict
    CONFLICT(HttpStatus.CONFLICT, "요청이 현재 상태와 충돌합니다."),
    NICKNAME_TAKEN(HttpStatus.CONFLICT, "이미 사용 중인 닉네임입니다."),
    GROUP_MEMBER_RECORDS_BUSY(HttpStatus.CONFLICT, "참여자의 공약을 처리 중입니다. 잠시 후 다시 시도해 주세요."),
    GROUP_OWNER_CANNOT_LEAVE(HttpStatus.CONFLICT, "모임장은 나가기 대신 모임을 종료해야 합니다."),
    GROUP_CAPACITY_BELOW_MEMBER_COUNT(HttpStatus.CONFLICT, "현재 참여 인원보다 정원을 줄일 수 없습니다."),
    GROUP_CLOSED(HttpStatus.CONFLICT, "모임이 종료되어 더 이상 입장할 수 없습니다."),
    GROUP_FULL(HttpStatus.CONFLICT, "모임 정원이 가득 찼습니다. 모임 정보를 다시 확인해 주세요."),
    GROUP_INVITE_CODE_CHANGED(HttpStatus.CONFLICT, "초대 코드가 변경되었습니다. 모임장에게 새로운 코드를 받아 주세요."),
    ALREADY_SIGNED_UP(HttpStatus.CONFLICT, "이미 가입한 소셜 계정입니다."),
    REFRESH_TOKEN_RACE(HttpStatus.CONFLICT, "토큰이 이미 갱신되었습니다. 최신 토큰을 사용해 주세요."),

    // 413 Payload Too Large
    PAYLOAD_TOO_LARGE(HttpStatus.PAYLOAD_TOO_LARGE, "요청 크기가 너무 큽니다."),

    // 415 Unsupported Media Type
    UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "지원하지 않는 요청 형식입니다."),

    // 500 Internal Server Error
    INTERNAL_SERVER_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "서버 내부 오류가 발생했습니다."),

    // 503 Service Unavailable
    SERVICE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "잠시 후 다시 시도해 주세요."),
    SOCIAL_LOGIN_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "소셜 로그인 서비스에 연결할 수 없습니다. 잠시 후 다시 시도해 주세요."),
    GROUP_CREATION_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "모임을 만들지 못했습니다. 잠시 후 다시 시도해 주세요."),
    ;

    override val code: String get() = name

    companion object {
        fun from(
            status: HttpStatusCode,
        ): BaseErrorCode {
            return entries.firstOrNull { it.status.value() == status.value() }
                ?: object : BaseErrorCode {
                    override val status = status
                    override val code = "HTTP_${status.value()}"
                    override val message =
                        if (status.is4xxClientError) {
                            "요청을 처리할 수 없습니다."
                        } else {
                            INTERNAL_SERVER_ERROR.message
                        }
                }
        }
    }
}
