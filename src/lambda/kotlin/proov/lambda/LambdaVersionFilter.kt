package proov.lambda

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Profile
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter

@Component
@Profile("lambda")
@Order(Ordered.HIGHEST_PRECEDENCE)
class LambdaVersionFilter(
    @Value("\${AWS_LAMBDA_FUNCTION_NAME:local}")
    private val functionName: String,

    @Value("\${AWS_LAMBDA_FUNCTION_VERSION:local}")
    private val functionVersion: String,
) : OncePerRequestFilter() {
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        // 배포 상태 확인에만 실행 버전을 표시해 Gateway가 새 별칭을 호출했는지 검증한다.
        if (request.requestURI == "/actuator/health") {
            response.setHeader("X-Proov-Lambda-Function", functionName)
            response.setHeader("X-Proov-Lambda-Version", functionVersion)
        }

        filterChain.doFilter(request, response)
    }
}
