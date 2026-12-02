package proov.domain.auth.oidc

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.test.web.client.ExpectedCount
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withServerError
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestTemplate
import proov.domain.user.enums.SocialProvider
import proov.global.config.OAuthProperties
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Duration
import java.time.Instant
import java.util.Date

class SocialTokenVerifierTests {

    private val key: RSAKey = RSAKeyGenerator(2048).keyID("test-key").generate()
    private val restTemplate = RestTemplate()
    private val server = MockRestServiceServer.bindTo(restTemplate).build()
    private val verifier = SocialTokenVerifier(
        OAuthProperties(kakao = OAuthProperties.Kakao(listOf(CLIENT_ID))),
        restTemplate,
    )

    @Test
    fun returnsSubjectOfValidIdToken() {
        respondWithKeys()

        assertThat(verifier.verify(SocialProvider.KAKAO, idToken()).socialId).isEqualTo("kakao-user")
    }
    @Test
    fun verifiesAppleAndGoogleWithTheirOwnIssuerAndPublicKeyEndpoint() {
        for (provider in listOf(SocialProvider.APPLE, SocialProvider.GOOGLE)) {
            val http = RestTemplate()
            val mockServer = MockRestServiceServer.bindTo(http).build()
            val metadata = OidcProvider.entries.first { it.socialProvider == provider }
            mockServer.expect(requestTo(metadata.jwkSetUri))
                .andRespond(withSuccess(JWKSet(key.toPublicJWK()).toString(), MediaType.APPLICATION_JSON))
            val verifier = SocialTokenVerifier(OAuthProperties(
                apple = OAuthProperties.Apple(clientIds = listOf(CLIENT_ID)),
                google = OAuthProperties.Provider(listOf(CLIENT_ID)),
            ), http)
            val claims = JWTClaimsSet.Builder().issuer(metadata.issuers.first()).subject("social-user")
                .audience(CLIENT_ID).issueTime(Date.from(Instant.now()))
                .expirationTime(Date.from(Instant.now().plusSeconds(300))).build()
            val token = SignedJWT(JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.keyID).build(), claims)
                .apply { sign(RSASSASigner(key)) }.serialize()
            assertThat(verifier.verify(provider, token).clientId).isEqualTo(CLIENT_ID)
            mockServer.verify()
        }
    }

    @Test
    fun rejectsTokenForAnotherAudience() {
        respondWithKeys()

        assertErrorCode(idToken(audience = "other-app"), ErrorCode.INVALID_ID_TOKEN)
    }

    @Test
    fun rejectsTokenFromAnotherIssuer() {
        respondWithKeys()

        assertErrorCode(idToken(issuer = "https://accounts.google.com"), ErrorCode.INVALID_ID_TOKEN)
    }

    @Test
    fun rejectsExpiredToken() {
        respondWithKeys()

        assertErrorCode(idToken(expiresAt = Instant.now().minus(Duration.ofHours(1))), ErrorCode.INVALID_ID_TOKEN)
    }

    @Test
    fun rejectsTokenWithoutExpiration() {
        respondWithKeys()

        assertErrorCode(idToken(includeExpiration = false), ErrorCode.INVALID_ID_TOKEN)
    }

    @Test
    fun rejectsTokenWithoutIssuedAt() {
        respondWithKeys()

        assertErrorCode(idToken(includeIssuedAt = false), ErrorCode.INVALID_ID_TOKEN)
    }

    @Test
    fun rejectsTokenWithoutSubject() {
        respondWithKeys()

        assertErrorCode(idToken(subject = null), ErrorCode.INVALID_ID_TOKEN)
    }

    @Test
    fun rejectsTokenWithBlankSubject() {
        respondWithKeys()

        assertErrorCode(idToken(subject = " "), ErrorCode.INVALID_ID_TOKEN)
    }

    @Test
    fun reusesCachedKeysAcrossLoginRequests() {
        server.expect(ExpectedCount.once(), requestTo(KAKAO_JWKS))
            .andRespond(withSuccess(JWKSet(key.toPublicJWK()).toString(), MediaType.APPLICATION_JSON))

        assertThat(verifier.verify(SocialProvider.KAKAO, idToken()).socialId).isEqualTo("kakao-user")
        assertThat(verifier.verify(SocialProvider.KAKAO, idToken()).socialId).isEqualTo("kakao-user")
        server.verify()
    }

    @Test
    fun rejectsMalformedToken() {
        assertErrorCode("not-a-jwt", ErrorCode.INVALID_ID_TOKEN)
    }
    @Test
    fun rejectsTokenSignedByUnknownKey() {
        respondWithKeys()
        val otherKey = RSAKeyGenerator(2048).keyID("test-key").generate()

        assertErrorCode(idToken(signingKey = otherKey), ErrorCode.INVALID_ID_TOKEN)
    }

    @Test
    fun reportsUnavailableWhenKeysCannotBeFetched() {
        server.expect(ExpectedCount.manyTimes(), requestTo(KAKAO_JWKS)).andRespond(withServerError())

        assertErrorCode(idToken(), ErrorCode.SOCIAL_LOGIN_UNAVAILABLE)
    }

    private fun respondWithKeys() {
        server.expect(ExpectedCount.manyTimes(), requestTo(KAKAO_JWKS))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess(JWKSet(key.toPublicJWK()).toString(), MediaType.APPLICATION_JSON))
    }

    private fun assertErrorCode(idToken: String, errorCode: ErrorCode) {
        assertThatThrownBy { verifier.verify(SocialProvider.KAKAO, idToken) }
            .isInstanceOfSatisfying(CustomException::class.java) { assertThat(it.errorCode).isEqualTo(errorCode) }
    }

    private fun idToken(
        issuer: String = "https://kauth.kakao.com",
        audience: String = CLIENT_ID,
        expiresAt: Instant = Instant.now().plus(Duration.ofHours(1)),
        signingKey: RSAKey = key,
        includeExpiration: Boolean = true,
        includeIssuedAt: Boolean = true,
        subject: String? = "kakao-user",
    ): String {
        val claims = JWTClaimsSet.Builder()
            .issuer(issuer)
            .audience(audience)
            .subject(subject)
            .apply {
                if (includeIssuedAt) issueTime(Date.from(expiresAt.minus(Duration.ofHours(2))))
                if (includeExpiration) expirationTime(Date.from(expiresAt))
            }
            .build()
        return SignedJWT(JWSHeader.Builder(JWSAlgorithm.RS256).keyID(signingKey.keyID).build(), claims)
            .apply { sign(RSASSASigner(signingKey)) }
            .serialize()
    }

    companion object {
        private const val CLIENT_ID = "kakao-app-key"
        private const val KAKAO_JWKS = "https://kauth.kakao.com/.well-known/jwks.json"
    }
}
