package proov.global.config

import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Configuration

// 앱 시작 시 인증 정책 값을 바인딩한다.
// 요청마다 생성되는 인증 처리 객체나 로그인 상태 저장소는 아니다.
@Configuration
@EnableConfigurationProperties(
    AuthProperties::class,
    LoginAttemptProperties::class,
    SocialUnlinkProperties::class,
)
class AuthConfig
