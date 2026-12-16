package proov.global.config

import jakarta.validation.constraints.AssertTrue
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

// 로그인 시도의 유효 시간이다. 환경별로 조정할 수 있게 설정값으로 둔다.
@Validated
@ConfigurationProperties(prefix = "proov.auth.login-attempt")
data class LoginAttemptProperties(
    // 짧게만 유효하게 해, 탈취한 ID 토큰을 나중에 다른 로그인 요청에 붙이지 못하게 한다.
    val ttl: Duration = Duration.ofMinutes(5),
) {
    @get:AssertTrue(message = "로그인 시도 유효 시간은 1초 이상 10분 이하여야 합니다.")
    val isTtlValid: Boolean
        get() = ttl >= Duration.ofSeconds(1) && ttl <= Duration.ofMinutes(10)
}
