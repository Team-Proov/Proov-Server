package proov.global.auth.jwt.components

import com.nimbusds.jose.jwk.source.ImmutableSecret
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.security.oauth2.jose.jws.MacAlgorithm
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder
import proov.global.auth.jwt.config.JwtProperties
import java.time.Duration
import java.time.Clock
import java.time.temporal.ChronoUnit
import javax.crypto.spec.SecretKeySpec

class AccessTokenGeneratorTests {
    @Test
    fun signsOurMemberIdentityAndUsesTheConfiguredLifetime() {
        val secret = "test-signing-secret-with-at-least-32-bytes"
        val properties = JwtProperties("proov", secret, Duration.ofMinutes(30))
        val secretKey = SecretKeySpec(secret.toByteArray(), "HmacSHA256")
        val generator = AccessTokenGenerator(NimbusJwtEncoder(ImmutableSecret(secretKey)), properties, Clock.systemUTC())
        val decoder = NimbusJwtDecoder.withSecretKey(secretKey).macAlgorithm(MacAlgorithm.HS256).build()

        val token = generator.generate("0ABCDEFGHJKMN", "0ABCDEFGHJKMP")
        val decodedToken = decoder.decode(token.value)

        assertThat(decodedToken.subject).isEqualTo("0ABCDEFGHJKMN")
        assertThat(decodedToken.getClaimAsString("iss")).isEqualTo("proov")
        assertThat(decodedToken.headers["alg"]).isEqualTo("HS256")
        assertThat(decodedToken.expiresAt).isEqualTo(token.expiresAt.truncatedTo(ChronoUnit.SECONDS))
        assertThat(Duration.between(decodedToken.issuedAt, decodedToken.expiresAt)).isEqualTo(properties.accessTokenTtl)
    }
}
