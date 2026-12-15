package proov.global.config

import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Profile
import org.springframework.scheduling.annotation.EnableScheduling

// Lambda는 요청이 끝나면 실행 환경이 동결될 수 있어 상시 서버에서만 정리 작업을 실행한다.
@Configuration
@Profile("!lambda")
@EnableScheduling
class SchedulingConfig
