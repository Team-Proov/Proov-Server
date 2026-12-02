package proov.global.auth.jwt.config

import jakarta.validation.constraints.AssertTrue
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

// Proov Access JWT의 발급과 검증이 같은 발급자, 서명키와 유효기간을 사용하도록 묶은 설정이다.
@Validated
@ConfigurationProperties(prefix = "proov.jwt")
data class JwtProperties(
    // 발급 시 iss에 넣고 요청 인증 시 같은 값인지 비교한다.
    @field:NotBlank
    val issuer: String,

    // HS256은 같은 비밀키로 서명과 검증을 하므로 환경변수로 충분한 길이의 난수를 주입한다.
    @field:NotBlank
    @field:Size(min = 32)
    val secret: String,

    // 발급 시각에 더해 exp를 계산한다. Refresh Token의 유효기간과는 별도 정책이다.
    val accessTokenTtl: Duration,
) {
    @get:AssertTrue(message = "Access Token 유효기간은 1초 이상이어야 합니다.")
    val isAccessTokenTtlPositive: Boolean
        get() = accessTokenTtl >= Duration.ofSeconds(1)
}
