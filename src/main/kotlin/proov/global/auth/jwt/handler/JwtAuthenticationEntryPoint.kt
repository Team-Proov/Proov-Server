package proov.global.auth.jwt.handler

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.security.authentication.InsufficientAuthenticationException
import org.springframework.security.core.AuthenticationException
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.OAuth2ErrorCodes
import org.springframework.security.oauth2.jwt.JwtValidationException
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.stereotype.Component
import org.springframework.web.servlet.HandlerExceptionResolver
import proov.global.auth.jwt.components.AccessTokenExpiryValidator
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

// 필터에서 발생한 인증 실패와 세션 조회 오류를 MVC의 공통 예외 처리기로 전달한다.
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
        val exceptionToResolve = when {
            // DB 장애 같은 서버 오류는 원인을 보존해야 공통 핸들러가 503/500으로 구분한다.
            // 이를 401로 바꾸면 앱이 정상 토큰을 버리고 불필요한 재로그인을 요구하게 된다.
            authException is OAuth2AuthenticationException && authException.error.errorCode == OAuth2ErrorCodes.SERVER_ERROR -> authException

            authException is InsufficientAuthenticationException -> CustomException(ErrorCode.UNAUTHORIZED)

            authException.hasExpiredTokenError() -> CustomException(ErrorCode.EXPIRED_TOKEN)

            else -> CustomException(ErrorCode.INVALID_TOKEN)
        }

        // 인증 필터에서 실패해 아직 MVC 핸들러가 정해지지 않았으므로 handler 자리에 null을 전달한다.
        resolver.resolveException(request, response, null, exceptionToResolve)
    }

    private fun Throwable.hasExpiredTokenError(): Boolean {
        return generateSequence(this) { it.cause }
            .filterIsInstance<JwtValidationException>()
            .any { exception -> exception.errors.any { it.errorCode == AccessTokenExpiryValidator.EXPIRED_TOKEN } }
    }
}
