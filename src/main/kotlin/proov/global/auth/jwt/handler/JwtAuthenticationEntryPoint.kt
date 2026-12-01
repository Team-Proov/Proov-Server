package proov.global.auth.jwt.handler

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.security.authentication.InsufficientAuthenticationException
import org.springframework.security.core.AuthenticationException
import org.springframework.security.oauth2.jwt.JwtValidationException
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.stereotype.Component
import org.springframework.web.servlet.HandlerExceptionResolver
import proov.global.auth.jwt.components.AccessTokenExpiryValidator
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

@Component
class JwtAuthenticationEntryPoint(
    @Qualifier("handlerExceptionResolver")
    private val resolver: HandlerExceptionResolver,
) : AuthenticationEntryPoint {

    override fun commence(
        request: HttpServletRequest,
        response: HttpServletResponse,
        authException: AuthenticationException,
    ) {
        // 앱이 재인증 여부를 판단하도록 토큰 부재·만료·위변조를 구분한다.
        val errorCode = when {
            authException is InsufficientAuthenticationException -> ErrorCode.UNAUTHORIZED
            authException.hasValidationError(ErrorCode.AUTH_STORAGE_UNAVAILABLE.name) -> ErrorCode.AUTH_STORAGE_UNAVAILABLE
            authException.isExpired() -> ErrorCode.EXPIRED_TOKEN
            else -> ErrorCode.INVALID_TOKEN
        }
        // 필터에서 발생한 예외도 공통 응답 형식을 유지한다.
        resolver.resolveException(request, response, null, CustomException(errorCode))
    }

    private fun Throwable.isExpired(): Boolean {
        return generateSequence(this) { it.cause }
            .filterIsInstance<JwtValidationException>()
            .any { e -> e.errors.any { it.errorCode == AccessTokenExpiryValidator.EXPIRED_TOKEN } }
    }

    private fun Throwable.hasValidationError(
        code: String,
    ): Boolean {
        return generateSequence(this) { it.cause }
            .filterIsInstance<JwtValidationException>()
            .any { exception -> exception.errors.any { it.errorCode == code } }
    }
}
