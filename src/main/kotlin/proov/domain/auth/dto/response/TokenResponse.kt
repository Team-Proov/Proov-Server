package proov.domain.auth.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.global.auth.jwt.dto.TokenDto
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
) {
    companion object {
        fun from(
            accessToken: TokenDto,
        ): TokenResponse {
            return TokenResponse(accessToken.value, accessToken.expiresAt)
        }
    }
}
