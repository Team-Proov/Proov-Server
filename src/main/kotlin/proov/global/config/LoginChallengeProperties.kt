package proov.global.config

import jakarta.validation.constraints.AssertTrue
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

// 로그인 시도는 짧게만 유효하게 해 탈취한 ID 토큰을 나중에 다른 요청에 붙이지 못하게 한다.
@Validated
@ConfigurationProperties(prefix = "proov.auth.login-challenge")
data class LoginChallengeProperties(
    val ttl: Duration = Duration.ofMinutes(5),
) {
    @get:AssertTrue(message = "로그인 시도 유효기간은 1초 이상 10분 이하여야 합니다.")
    val isTtlValid: Boolean
        get() = ttl >= Duration.ofSeconds(1) && ttl <= Duration.ofMinutes(10)
}
