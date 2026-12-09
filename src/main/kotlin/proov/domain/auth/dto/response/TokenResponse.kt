package proov.domain.auth.dto.response

import proov.global.auth.jwt.dto.TokenDto
import java.time.Instant

class TokenResponse private constructor(
    val accessToken: String,
    val accessTokenExpiresAt: Instant,
    val refreshToken: String,
    val refreshTokenExpiresAt: Instant,
) {
    companion object {
        fun from(
            accessToken: TokenDto,
            refreshToken: TokenDto,
        ): TokenResponse {
            return TokenResponse(
                accessToken = accessToken.value,
                accessTokenExpiresAt = accessToken.expiresAt,
                refreshToken = refreshToken.value,
                refreshTokenExpiresAt = refreshToken.expiresAt,
            )
        }
    }
}
