package proov.global.config

import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

@Configuration
@EnableConfigurationProperties(AuthProperties::class)
class ClockConfig {
    /** 인증 만료 시각을 UTC로 통일하고 테스트에서 시간을 제어하기 위해 주입한다. */
    @Bean
    fun clock(): Clock {
        return Clock.systemUTC()
    }
}
