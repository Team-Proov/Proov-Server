package proov.global.exception

import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode

enum class ErrorCode(
    override val status: HttpStatus,
    override val message: String,
) : BaseErrorCode {
    // 400 Bad Request
    INVALID_INPUT(HttpStatus.BAD_REQUEST, "입력값이 올바르지 않습니다."),
    PROMISE_TARGET_INVALID(HttpStatus.BAD_REQUEST, "주간 목표는 1~7일, 하루 인증 목표는 1~10회로 입력해 주세요."),
    PROMISE_PERIOD_INVALID(HttpStatus.BAD_REQUEST, "매일 공약은 3일 이상, 주간 공약은 7일 이상이며 최대 84일까지 설정할 수 있어요."),
    PROMISE_START_DATE_INVALID(HttpStatus.BAD_REQUEST, "공약 시작일은 요청한 날부터 30일 이내로 선택해 주세요."),
    PROMISE_START_DATE_IMMUTABLE(HttpStatus.BAD_REQUEST, "공약 시작일은 처음 저장한 날짜에서 변경할 수 없어요."),
    PROMISE_END_DATE_PASSED(HttpStatus.BAD_REQUEST, "공약 종료일은 오늘 이전 날짜로 변경할 수 없어요."),
    VERIFICATION_METHOD_MISMATCH(HttpStatus.BAD_REQUEST, "이 공약에서 선택한 인증 방식으로 인증해 주세요."),
    NICKNAME_LENGTH(HttpStatus.BAD_REQUEST, "닉네임은 1~15자로 입력해 주세요."),
    NICKNAME_INVALID_CHAR(HttpStatus.BAD_REQUEST, "닉네임에 사용할 수 없는 문자가 있습니다."),
    NICKNAME_EMOJI_NOT_ALLOWED(HttpStatus.BAD_REQUEST, "닉네임에는 이모지를 사용할 수 없습니다."),
    PHOTO_FILE_DAMAGED(HttpStatus.BAD_REQUEST, "사진 파일이 손상되어 올릴 수 없어요. 다른 사진을 골라 주세요."),
    PHOTO_UPLOAD_INVALID(HttpStatus.BAD_REQUEST, "올린 파일이 요청한 사진 정보와 달라요. 사진을 다시 올려 주세요."),

    // 401 Unauthorized
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "인증이 필요합니다."),
    LOGIN_ATTEMPT_INVALID(HttpStatus.UNAUTHORIZED, "로그인 유효 시간이 지났거나 이미 사용한 로그인 요청이에요. 소셜 로그인을 처음부터 다시 진행해 주세요."),
    EXPIRED_TOKEN(HttpStatus.UNAUTHORIZED, "토큰이 만료되었습니다."),
    INVALID_TOKEN(HttpStatus.UNAUTHORIZED, "유효하지 않은 토큰입니다."),
    INVALID_ID_TOKEN(HttpStatus.UNAUTHORIZED, "소셜 로그인 정보가 올바르지 않습니다."),
    REFRESH_TOKEN_INVALID(HttpStatus.UNAUTHORIZED, "유효하지 않은 재발급 토큰입니다."),
    REFRESH_TOKEN_REUSED(HttpStatus.UNAUTHORIZED, "재사용이 감지되어 로그인 세션을 종료했습니다."),

    // 403 Forbidden
    FORBIDDEN(HttpStatus.FORBIDDEN, "접근 권한이 없습니다."),
    GROUP_OWNER_ONLY(HttpStatus.FORBIDDEN, "모임장만 할 수 있는 작업이에요. 모임장에게 요청해 주세요."),
    CHEER_TO_SELF_NOT_ALLOWED(HttpStatus.FORBIDDEN, "내 공약에는 응원을 보낼 수 없어요. 모임 친구의 공약을 선택해 주세요."),

    // 404 Not Found
    RESOURCE_NOT_FOUND(HttpStatus.NOT_FOUND, "요청한 리소스를 찾을 수 없습니다."),
    PROMISE_NOT_FOUND(HttpStatus.NOT_FOUND, "공약을 찾을 수 없거나 참여 중인 모임의 공약이 아니에요."),
    GROUP_NOT_FOUND(HttpStatus.NOT_FOUND, "모임을 찾을 수 없어요. 초대 코드를 다시 확인해 주세요."),
    GROUP_MEMBER_NOT_FOUND(HttpStatus.NOT_FOUND, "모임에서 해당 멤버를 찾을 수 없어요."),
    VERIFICATION_NOT_FOUND(HttpStatus.NOT_FOUND, "인증을 찾을 수 없거나 해당 공약에 속한 인증이 아니에요."),
    INVITE_CODE_NOT_FOUND(HttpStatus.NOT_FOUND, "사용할 수 있는 초대 코드를 찾지 못했어요. 코드를 다시 확인하거나 모임장에게 새 코드를 받아 주세요."),
    PHOTO_NOT_FOUND(HttpStatus.NOT_FOUND, "사진을 찾을 수 없어요. 사진을 다시 올려 주세요."),
    GROUP_MEMBER_NOT_FOUND(HttpStatus.NOT_FOUND, "모임에서 해당 멤버를 찾을 수 없어요."),

    // 405 Method Not Allowed
    METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "지원하지 않는 HTTP 메서드입니다."),

    // 406 Not Acceptable
    NOT_ACCEPTABLE(HttpStatus.NOT_ACCEPTABLE, "지원하지 않는 응답 형식입니다."),

    // 409 Conflict
    CONFLICT(HttpStatus.CONFLICT, "요청이 현재 상태와 충돌합니다."),
    CHEER_ALREADY_SENT(HttpStatus.CONFLICT, "이 인증에는 이미 응원을 보냈어요."),
    CHEER_ALREADY_SENT_TODAY(HttpStatus.CONFLICT, "오늘 이 대상에 이미 응원을 보냈어요. 내일 다시 응원해 주세요."),
    PROMISE_REVISION_LIMIT(HttpStatus.CONFLICT, "공약은 세 번까지 수정할 수 있습니다."),
    VERIFICATION_OUTSIDE_PROMISE_PERIOD(HttpStatus.CONFLICT, "공약 기간에만 인증할 수 있어요. 공약 시작일과 종료일을 확인해 주세요."),
    NICKNAME_TAKEN(HttpStatus.CONFLICT, "이미 사용 중인 닉네임입니다."),
    GROUP_CAPACITY_REACHED(HttpStatus.CONFLICT, "정원이 가득 차 입장할 수 없어요. 다른 모임에 참여하거나 새 모임을 만들어 주세요."),
    INVITE_CODE_CHANGED(HttpStatus.CONFLICT, "초대 코드가 변경되어 입장할 수 없어요. 모임장에게 새 초대 코드를 받아 주세요."),
    GROUP_ENDED(HttpStatus.CONFLICT, "종료된 모임에서는 요청을 처리할 수 없어요."),
    GROUP_CAPACITY_BELOW_MEMBER_COUNT(HttpStatus.CONFLICT, "현재 참여 인원보다 적은 정원으로는 바꿀 수 없어요. 참여 인원 이상으로 설정해 주세요."),
    ALREADY_SIGNED_UP(HttpStatus.CONFLICT, "이미 가입한 소셜 계정입니다."),
    REFRESH_TOKEN_RACE(HttpStatus.CONFLICT, "토큰이 이미 갱신되었습니다. 최신 토큰을 사용해 주세요."),
    PHOTO_NOT_UPLOADED(HttpStatus.CONFLICT, "사진 업로드가 아직 끝나지 않았어요. 업로드를 마친 뒤 다시 시도해 주세요."),
    PHOTO_ALREADY_ATTACHED(HttpStatus.CONFLICT, "이미 다른 곳에 사용한 사진이에요. 사진을 새로 올려 주세요."),

    // 413 Payload Too Large
    PAYLOAD_TOO_LARGE(HttpStatus.PAYLOAD_TOO_LARGE, "요청 크기가 너무 큽니다."),
    PHOTO_SIZE_EXCEEDED(HttpStatus.PAYLOAD_TOO_LARGE, "사진은 10MB 이하만 올릴 수 있어요. 용량을 줄이거나 다른 사진을 골라 주세요."),
    PHOTO_RESOLUTION_EXCEEDED(HttpStatus.PAYLOAD_TOO_LARGE, "사진의 가로세로 크기가 너무 커요. 해상도를 줄이거나 다른 사진을 골라 주세요."),

    // 415 Unsupported Media Type
    UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "지원하지 않는 요청 형식입니다."),
    PHOTO_TYPE_NOT_SUPPORTED(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "JPEG 또는 PNG 사진만 올릴 수 있어요. 다른 사진을 골라 주세요."),

    // 500 Internal Server Error
    INTERNAL_SERVER_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "서버 내부 오류가 발생했습니다."),

    // 503 Service Unavailable
    SERVICE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "잠시 후 다시 시도해 주세요."),
    SOCIAL_LOGIN_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "소셜 로그인 서비스에 연결할 수 없습니다. 잠시 후 다시 시도해 주세요."),
    INVITE_CODE_GENERATION_FAILED(HttpStatus.SERVICE_UNAVAILABLE, "초대 코드를 발급하지 못해 모임을 만들 수 없어요. 잠시 후 다시 시도해 주세요."),
    PHOTO_STORAGE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "지금은 사진을 올릴 수 없어요. 잠시 후 다시 시도해 주세요."),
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
