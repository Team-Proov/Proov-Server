package proov.config

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@TestConfiguration(proxyBeanMethods = false)
class VerificationClockConfig {
    @Bean
    @Primary
    fun verificationClock(): Clock {
        // 같은 시각의 인증 정렬과 UTC 날짜가 바뀐 직후의 미국 현지 날짜를 함께 확인한다.
        return Clock.fixed(Instant.parse("2026-03-15T00:15:00.123456789Z"), ZoneOffset.UTC)
    }
}
