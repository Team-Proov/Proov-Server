package proov.global.config

import jakarta.validation.constraints.AssertTrue
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

// 회원 정책 가운데 운영하면서 조정할 값을 설정으로 둔다.
@Validated
@ConfigurationProperties(prefix = "proov.user")
data class UserProperties(
    // 시간대를 바꾼 뒤 다시 바꿀 수 있을 때까지의 간격이다. 0이면 제한하지 않는다.
    val timeZoneChangeInterval: Duration = Duration.ofHours(24),
) {
    @get:AssertTrue(message = "시간대 변경 간격은 0 이상 7일 이하여야 합니다.")
    val isTimeZoneChangeIntervalValid: Boolean
        get() = !timeZoneChangeInterval.isNegative && timeZoneChangeInterval <= Duration.ofDays(7)
}
