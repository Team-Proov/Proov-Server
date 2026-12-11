package proov.global.config

import jakarta.validation.constraints.AssertTrue
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

// 운영 정책을 코드 변경 없이 조정하되 잘못된 유효기간으로 실행되는 것을 막는다.
@Validated
@ConfigurationProperties(prefix = "proov.auth")
data class AuthProperties(
    // 실패한 연결 해제를 주기적으로 수거하되 DB 폴링 빈도를 제한한다.
    val unlinkRetryDelay: Duration = Duration.ofSeconds(30),

    // 장기 인증 정보의 사용 기간을 제한한다. 고정 표준값이 아닌 서비스 초기 정책이다.
    val refreshTokenTtl: Duration = Duration.ofDays(30),

    // 정상 중복 요청을 탈취로 즉시 판단하지 않되 이전 토큰은 재발급하지 않는다.
    val refreshReuseGrace: Duration = Duration.ofSeconds(10),
) {
    @get:AssertTrue(message = "세션 수명은 1분과 재사용 유예보다 길어야 하며, 재사용 유예는 1초 이상이어야 합니다.")
    val isTimingValid: Boolean
        get() {
            // 연결 해제 재시도 주기가 지나치게 짧으면 DB를 연속 조회하므로 최소 1초를 요구한다.
            if (unlinkRetryDelay < Duration.ofSeconds(1)) {
                return false
            }

            // 재발급을 허용할 최소 잔여 시간보다 전체 로그인 수명이 길어야 한다.
            if (refreshTokenTtl <= MIN_SESSION_REMAINING) {
                return false
            }

            // 1초 미만의 유예는 정상적인 네트워크 중복도 즉시 재사용으로 판단할 수 있다.
            if (refreshReuseGrace < Duration.ofSeconds(1)) {
                return false
            }

            return refreshTokenTtl > refreshReuseGrace
        }

    companion object {
        val MIN_SESSION_REMAINING: Duration = Duration.ofMinutes(1)
    }
}
