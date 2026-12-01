package proov.global.auth.jwt.components

import org.springframework.security.oauth2.jwt.Jwt
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

/** 회원 ID는 요청 본문이 아니라 검증된 JWT에서만 꺼내 타인 계정 조작을 막는다. */
fun Jwt.requireUserId(): String {
    return subject?.takeIf { it.isNotBlank() } ?: throw CustomException(ErrorCode.UNAUTHORIZED)
}
