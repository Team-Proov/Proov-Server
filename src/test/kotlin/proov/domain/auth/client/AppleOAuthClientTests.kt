package proov.domain.auth.client

import com.nimbusds.jose.crypto.ECDSAVerifier
import com.nimbusds.jose.jwk.Curve
import com.nimbusds.jose.jwk.gen.ECKeyGenerator
import com.nimbusds.jwt.SignedJWT
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.springframework.http.MediaType
import org.springframework.mock.http.client.MockClientHttpRequest
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import proov.domain.auth.dto.VerifiedSocialIdentity
import proov.domain.auth.oidc.SocialTokenVerifier
import proov.domain.auth.token.SocialTokenCipher
import proov.domain.user.enums.SocialProvider
import proov.global.config.OAuthProperties
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.net.URLDecoder
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import org.springframework.web.client.RestTemplate

class AppleOAuthClientTests : StringSpec({
    "인가 코드를 ES256 client_secret으로 교환하고 암호화한 토큰만 반환한다" {
        val signingKey = ECKeyGenerator(Curve.P_256).keyID("test-key").generate()
        val keyFile = Files.createTempFile("apple-test-", ".p8")
        try {
            Files.writeString(keyFile, "-----BEGIN PRIVATE KEY-----\n" + Base64.getEncoder().encodeToString(signingKey.toECPrivateKey().encoded) + "\n-----END PRIVATE KEY-----")
            val properties = OAuthProperties(
                apple = OAuthProperties.Apple(listOf("apple-client"), "team-id", "test-key", keyFile.toString()),
                tokenEncryptionKey = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
            )
            val restTemplate = RestTemplate()
            val server = MockRestServiceServer.bindTo(restTemplate).build()
            val verifier = mockk<SocialTokenVerifier>()
            val identity = VerifiedSocialIdentity(SocialProvider.APPLE, "apple-user", "apple-client")
            every { verifier.verify(SocialProvider.APPLE, "returned-id-token", "nonce") } returns identity
            val cipher = SocialTokenCipher(properties)
            val client = AppleOAuthClient(properties, restTemplate, verifier, cipher, Clock.fixed(Instant.parse("2026-11-30T12:00:00Z"), ZoneOffset.UTC))

            server.expect(requestTo(AppleOAuthClient.TOKEN_ENDPOINT)).andExpect { request ->
                val form = decodeForm((request as MockClientHttpRequest).bodyAsString)
                form["client_id"] shouldBe "apple-client"
                form["code"] shouldBe "single-use-code"
                form["grant_type"] shouldBe "authorization_code"
                val jwt = SignedJWT.parse(form.getValue("client_secret"))
                jwt.header.algorithm.name shouldBe "ES256"
                jwt.header.keyID shouldBe "test-key"
                jwt.jwtClaimsSet.issuer shouldBe "team-id"
                jwt.jwtClaimsSet.subject shouldBe "apple-client"
                jwt.verify(ECDSAVerifier(signingKey.toECPublicKey())) shouldBe true
                (jwt.jwtClaimsSet.expirationTime.time - jwt.jwtClaimsSet.issueTime.time) shouldBe 300_000L
            }.andRespond(withSuccess("""{"id_token":"returned-id-token","refresh_token":"provider-refresh"}""", MediaType.APPLICATION_JSON))
            server.expect(requestTo(AppleOAuthClient.REVOKE_ENDPOINT)).andExpect { request ->
                val form = decodeForm((request as MockClientHttpRequest).bodyAsString)
                form["token"] shouldBe "provider-refresh"
                form["token_type_hint"] shouldBe "refresh_token"
            }.andRespond(withSuccess())
            val credential = client.exchange("single-use-code", identity, "nonce")
            credential.encryptedRefreshToken.contains("provider-refresh") shouldBe false
            cipher.decrypt(credential.encryptedRefreshToken, "APPLE:apple-client:apple-user") shouldBe "provider-refresh"
            client.revoke("apple-user", credential)
            server.verify()
        } finally {
            Files.deleteIfExists(keyFile)
        }
    }
    "교환 결과가 다른 계정이면 자격증명을 저장하지 않는다" {
        val signingKey = ECKeyGenerator(Curve.P_256).generate()
        val keyFile = Files.createTempFile("apple-mismatch-test-", ".p8")
        try {
            Files.writeString(keyFile, "-----BEGIN PRIVATE KEY-----\n" + Base64.getEncoder().encodeToString(signingKey.toECPrivateKey().encoded) + "\n-----END PRIVATE KEY-----")
            val properties = OAuthProperties(
                apple = OAuthProperties.Apple(listOf("apple-client"), "team", "key", keyFile.toString()),
                tokenEncryptionKey = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
            )
            val restTemplate = RestTemplate()
            val server = MockRestServiceServer.bindTo(restTemplate).build()
            server.expect(requestTo(AppleOAuthClient.TOKEN_ENDPOINT))
                .andRespond(withSuccess("""{"id_token":"other-id","refresh_token":"secret"}""", MediaType.APPLICATION_JSON))
            val verifier = mockk<SocialTokenVerifier>()
            every { verifier.verify(SocialProvider.APPLE, "other-id", "nonce") } returns
                VerifiedSocialIdentity(SocialProvider.APPLE, "another-user", "apple-client")
            val client = AppleOAuthClient(properties, restTemplate, verifier, SocialTokenCipher(properties), Clock.systemUTC())
            shouldThrow<CustomException> {
                client.exchange("code", VerifiedSocialIdentity(SocialProvider.APPLE, "user", "apple-client"), "nonce")
            }.errorCode shouldBe ErrorCode.INVALID_ID_TOKEN
        } finally {
            Files.deleteIfExists(keyFile)
        }
    }
})

private fun decodeForm(
    body: String,
): Map<String, String> {
    return body.split("&").associate { part ->
        val pair = part.split("=", limit = 2)
        URLDecoder.decode(pair[0], Charsets.UTF_8) to URLDecoder.decode(pair[1], Charsets.UTF_8)
    }
}
