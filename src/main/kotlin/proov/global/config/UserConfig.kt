package proov.global.config

import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Configuration

// 앱 시작 시 회원 정책 값(시간대 변경 간격)을 바인딩한다.
@Configuration
@EnableConfigurationProperties(UserProperties::class)
class UserConfig
