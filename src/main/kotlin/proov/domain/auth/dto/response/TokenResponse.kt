package proov.domain.auth.dto.response

import proov.global.auth.jwt.dto.TokenDto
import io.swagger.v3.oas.annotations.media.Schema
import java.time.Instant

data class TokenResponse(
    @field:Schema(
        description = "우리 서버가 발급한 Access JWT",
        nullable = false,
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    val accessToken: String,
    @field:Schema(
        description = "Access Token 만료 시각 (UTC)",
        nullable = false,
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    val accessTokenExpiresAt: Instant,
    @field:Schema(
        description = "사용할 때마다 교체하는 재발급 전용 난수 토큰",
        nullable = false,
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    val refreshToken: String,
    @field:Schema(
        description = "Refresh Token 만료 시각 (UTC)",
        nullable = false,
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    val refreshTokenExpiresAt: Instant,
) {
    companion object {
        fun from(
            accessToken: TokenDto,
            refreshToken: TokenDto,
        ): TokenResponse {
            return TokenResponse(accessToken.value, accessToken.expiresAt, refreshToken.value, refreshToken.expiresAt)
        }
    }

    override fun toString(): String {
        return "TokenResponse(accessToken=[REDACTED], refreshToken=[REDACTED])"
    }
}
