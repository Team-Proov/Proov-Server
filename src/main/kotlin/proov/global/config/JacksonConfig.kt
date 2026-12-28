package proov.global.config

import com.fasterxml.jackson.annotation.JsonFormat
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.LocalDate

@Configuration
class JacksonConfig {
    // 날짜는 YYYY-MM-DD 문자열로만 받는다. 기본 설정은 2026-12-12T15:00:00Z 같은 UTC 시각도 앞의 날짜만 잘라 받아들인다.
    // 한국 시간 13일 0시를 UTC로 바꿔 보낸 공약 시작일이 오류 없이 12일로 저장되므로, 시각이 섞인 값은 400으로 거절한다.
    @Bean
    fun strictLocalDateCustomizer(): JsonMapperBuilderCustomizer {
        return JsonMapperBuilderCustomizer { builder ->
            builder.withConfigOverride(LocalDate::class.java) { override ->
                override.setFormat(JsonFormat.Value.forLeniency(false))
            }
        }
    }
}
