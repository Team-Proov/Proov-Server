package proov.global.auth.jwt.dto

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

class TokenDtoTests {
    @Test
    fun carriesBothAccessAndOpaqueRefreshTokenValues() {
        val expiresAt = Instant.parse("2026-12-02T10:00:00Z")

        for (value in listOf("header.payload.signature", "opaque-refresh-token")) {
            val token = TokenDto.of(value, expiresAt)

            assertThat(token.value).isEqualTo(value)
            assertThat(token.expiresAt).isEqualTo(expiresAt)
        }
    }

    @Test
    fun defaultStringRepresentationDoesNotExposeTokenValues() {
        val token = TokenDto.of("sensitive-token-value", Instant.parse("2026-12-02T10:00:00Z"))

        assertThat(token.toString()).doesNotContain(token.value)
    }
}
