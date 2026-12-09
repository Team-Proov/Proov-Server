package proov.config

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicReference

// 토큰 만료를 실제로 기다리지 않고 재현하도록 운영 Clock 대신 테스트에서만 등록한다.
@TestConfiguration(proxyBeanMethods = false)
class AdjustableClockConfig {
    @Bean
    // 같은 타입의 운영 Clock보다 우선 주입해 모든 컴포넌트가 같은 테스트 시각을 보게 한다.
    @Primary
    fun adjustableClock(): AdjustableClock {
        return AdjustableClock()
    }
}

// 동시 API 요청에서도 시간 값을 안전하게 읽고 변경하도록 AtomicReference로 공유한다.
class AdjustableClock(
    private val current: AtomicReference<Instant> = AtomicReference(Instant.now()),
    private val zone: ZoneId = ZoneOffset.UTC,
) : Clock() {
    override fun instant(): Instant {
        return current.get()
    }

    override fun getZone(): ZoneId {
        return zone
    }

    override fun withZone(
        zone: ZoneId,
    ): Clock {
        // 시간대만 바꿔도 같은 시계이므로 현재 시각 참조는 그대로 공유한다.
        return AdjustableClock(current, zone)
    }

    // 이전 테스트에서 이동한 시간이 다음 테스트에 남지 않게 현재 시각으로 되돌린다.
    fun reset(
        instant: Instant = Instant.now(),
    ) {
        current.set(instant)
    }

    // sleep 없이 시각을 앞으로 옮겨 만료와 재시도 시점을 바로 검증한다.
    fun advance(
        duration: Duration,
    ) {
        current.updateAndGet { it.plus(duration) }
    }
}
