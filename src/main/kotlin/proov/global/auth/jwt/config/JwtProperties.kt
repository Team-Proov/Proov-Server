package proov.global.auth.jwt.config

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import jakarta.validation.constraints.AssertTrue
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

/** 우리 서버가 발급하는 Access JWT의 발급자·서명키·유효기간 설정. */
@Validated
@ConfigurationProperties(prefix = "proov.jwt")
data class JwtProperties(
    /** 검증 시 비교할 토큰 발급자(iss). */
    @field:NotBlank
    val issuer: String,
    /** HS256 서명키. 환경변수에서 충분한 길이의 난수로 주입한다. */
    @field:NotBlank
    @field:Size(min = 32)
    val secret: String,
    /** 토큰을 발급한 시점부터의 유효기간. */
    val accessTokenTtl: Duration,
) {
    @get:AssertTrue(message = "Access Token 유효기간은 1초 이상이어야 합니다.")
    val isAccessTokenTtlPositive: Boolean
        get() = accessTokenTtl >= Duration.ofSeconds(1)
}
