package proov.global.auth.jwt.components

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.security.oauth2.jwt.Jwt
import java.time.Instant

class AccessTokenExpiryValidatorTests {
    private val validator = AccessTokenExpiryValidator()

    @Test
    fun acceptsUnexpiredTokens() {
        val token = token(expiresAt = Instant.now().plusSeconds(3600))

        assertThat(validator.validate(token).hasErrors()).isFalse()
    }

    @Test
    fun marksExpiredTokensForTheAuthenticationEntryPoint() {
        val token = token(expiresAt = Instant.now().minusSeconds(3600))

        assertThat(validator.validate(token).errors).extracting("errorCode")
            .containsExactly(AccessTokenExpiryValidator.EXPIRED_TOKEN)
    }

    @Test
    fun doesNotTreatMissingExpirationAsAnExpiredToken() {
        val result = validator.validate(token(expiresAt = null))

        assertThat(result.hasErrors()).isTrue()
        assertThat(result.errors).extracting("errorCode").doesNotContain(AccessTokenExpiryValidator.EXPIRED_TOKEN)
    }

    @Test
    fun preservesNotBeforeValidationErrors() {
        val token = token(
            expiresAt = Instant.now().plusSeconds(7200),
            notBefore = Instant.now().plusSeconds(3600),
        )
        val result = validator.validate(token)

        assertThat(result.hasErrors()).isTrue()
        assertThat(result.errors).extracting("errorCode").doesNotContain(AccessTokenExpiryValidator.EXPIRED_TOKEN)
    }

    @Test
    fun preservesSpringsAllowedClockSkew() {
        val token = token(expiresAt = Instant.now().minusSeconds(5))

        assertThat(validator.validate(token).hasErrors()).isFalse()
    }

    private fun token(
        expiresAt: Instant?,
        notBefore: Instant? = null,
    ): Jwt {
        return Jwt.withTokenValue("test-token")
            .header("alg", "HS256")
            .claim("sub", "0ABCDEFGHJKMN")
            .issuedAt(Instant.now().minusSeconds(7200))
            .apply {
                if (expiresAt != null) expiresAt(expiresAt)
                if (notBefore != null) notBefore(notBefore)
            }
            .build()
    }
}
