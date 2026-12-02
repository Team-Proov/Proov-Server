package proov.domain.auth.dto.response

import proov.global.auth.jwt.dto.TokenDto
import java.time.Instant

class TokenResponse private constructor(
    val accessToken: String,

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
