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

// Security 필터의 인증 실패를 401 공통 응답으로 연결한다. Controller에서 제출받은 소셜 ID 토큰 오류는 이 경로가 아니다.
// BearerTokenAuthenticationFilter 또는 ExceptionTranslationFilter → 이 진입점 → GlobalExceptionHandler 순서로 처리한다.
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
        // 토큰 부재, 만료와 그 외 오류를 구분해야 앱이 로그인이나 재발급을 선택할 수 있다.
        val errorCode = when {
            authException is InsufficientAuthenticationException -> ErrorCode.UNAUTHORIZED
            authException.hasValidationError(ErrorCode.AUTH_STORAGE_UNAVAILABLE.name) -> ErrorCode.AUTH_STORAGE_UNAVAILABLE
            authException.hasExpiredTokenError() -> ErrorCode.EXPIRED_TOKEN
            else -> ErrorCode.INVALID_TOKEN
        }

        // 필터는 DispatcherServlet보다 앞에서 실행되므로 MVC 예외 처리기로 명시적으로 전달한다.
        resolver.resolveException(request, response, null, CustomException(errorCode))
    }

    private fun Throwable.hasExpiredTokenError(): Boolean {
        return generateSequence(this) { it.cause }
            .filterIsInstance<JwtValidationException>()
            .any { validationException ->
                validationException.errors.any { it.errorCode == AccessTokenExpiryValidator.EXPIRED_TOKEN }
            }
    }

    private fun Throwable.hasValidationError(
        code: String,
    ): Boolean {
        return generateSequence(this) { it.cause }
            .filterIsInstance<JwtValidationException>()
            .any { exception -> exception.errors.any { it.errorCode == code } }
    }
}
