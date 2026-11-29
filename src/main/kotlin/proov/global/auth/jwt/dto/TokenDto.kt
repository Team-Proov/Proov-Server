package proov.global.auth.jwt.dto

import java.time.Instant

class TokenDto private constructor(
    val value: String,
    val expiresAt: Instant,
) {
    override fun toString(): String {
        return "TokenDto(value=[REDACTED], expiresAt=$expiresAt)"
    }

    companion object {
        fun of(
            value: String,
            expiresAt: Instant,
        ): TokenDto {
            return TokenDto(value, expiresAt)
        }
    }
}
