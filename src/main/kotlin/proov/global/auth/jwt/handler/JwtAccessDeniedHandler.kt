package proov.global.auth.jwt.handler

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.web.access.AccessDeniedHandler
import org.springframework.stereotype.Component
import org.springframework.web.servlet.HandlerExceptionResolver
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

// 인증은 성공했지만 필요한 권한이 없는 요청을 403 공통 응답으로 연결한다. 토큰 부재나 검증 실패는 401 진입점이 맡는다.
// AuthorizationFilter → ExceptionTranslationFilter → 이 핸들러 → GlobalExceptionHandler 순서로 처리한다.
@Component
class JwtAccessDeniedHandler(
    @Qualifier("handlerExceptionResolver")
    private val resolver: HandlerExceptionResolver,
) : AccessDeniedHandler {

    override fun handle(
        request: HttpServletRequest,
        response: HttpServletResponse,
        accessDeniedException: AccessDeniedException,
    ) {
        // 필터 오류도 MVC 오류와 같은 JSON 형식과 로깅 규칙을 사용하도록 응답 작성을 위임한다.
        resolver.resolveException(
            request,
            response,
            null,
            CustomException(ErrorCode.FORBIDDEN),
        )
    }
}
