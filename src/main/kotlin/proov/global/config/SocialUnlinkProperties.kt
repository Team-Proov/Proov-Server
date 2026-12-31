package proov.global.config

import jakarta.validation.constraints.AssertTrue
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

// 회원탈퇴 뒤 실패한 소셜 연결 해제를 다시 시도하는 주기와 한 번에 처리하는 작업 수다.
@Validated
@ConfigurationProperties(prefix = "proov.auth.social-unlink")
data class SocialUnlinkProperties(
    // SocialUnlinkScheduler의 @Scheduled가 같은 설정 키를 읽는다. 여기서는 잘못된 값으로 실행되는 것만 막는다.
    val retryDelay: Duration = Duration.ofSeconds(30),

    // 작업마다 외부 제공자를 호출하므로 한 번의 실행이 오래 걸리지 않게 처리할 작업 수를 제한한다.
    val retryBatchSize: Int = 20,
) {
    @get:AssertTrue(message = "소셜 연결 해제 재시도 주기는 1초 이상이고 한 번에 처리하는 작업 수는 1 이상 100 이하여야 합니다.")
    val isRetryValid: Boolean
        get() = retryDelay >= Duration.ofSeconds(1) && retryBatchSize in 1..100
}
