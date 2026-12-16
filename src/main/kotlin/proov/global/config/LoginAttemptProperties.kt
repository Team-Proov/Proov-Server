package proov.global.config

import jakarta.validation.constraints.AssertTrue
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

// 로그인 시도의 유효 시간과 만료 행 정리 정책이다. 로그인 시작 API는 로그인 없이 호출할 때마다 행을 하나씩 저장하므로
// 정리 주기와 한 번에 지우는 행 수를 환경별로 조정할 수 있게 한다.
@Validated
@ConfigurationProperties(prefix = "proov.auth.login-attempt")
data class LoginAttemptProperties(
    // 짧게만 유효하게 해, 탈취한 ID 토큰을 나중에 다른 로그인 요청에 붙이지 못하게 한다.
    val ttl: Duration = Duration.ofMinutes(5),

    // LoginAttemptScheduler의 @Scheduled가 같은 설정 키를 읽는다. 여기서는 잘못된 값으로 실행되는 것만 막는다.
    val cleanupDelay: Duration = Duration.ofMinutes(1),

    // 한 번의 정리 트랜잭션이 삭제하는 최대 행 수다.
    val cleanupBatchSize: Int = 1_000,
) {
    @get:AssertTrue(message = "로그인 시도 유효 시간은 1초 이상 10분 이하여야 합니다.")
    val isTtlValid: Boolean
        get() = ttl >= Duration.ofSeconds(1) && ttl <= Duration.ofMinutes(10)

    @get:AssertTrue(message = "로그인 시도 정리 주기는 1초 이상이고 한 번에 지우는 행 수는 1 이상 10,000 이하여야 합니다.")
    val isCleanupValid: Boolean
        get() = cleanupDelay >= Duration.ofSeconds(1) && cleanupBatchSize in 1..10_000
}
