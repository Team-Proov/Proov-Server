package proov.domain.auth

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.MediaType
import org.springframework.test.web.client.ExpectedCount
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestTemplate
import proov.RedisContainer
import proov.TestcontainersConfiguration
import proov.domain.auth.oidc.SocialTokenVerifier
import proov.global.config.OAuthProperties
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import java.util.Date

private val httpSigningKey = RSAKeyGenerator(2048).keyID("http-provider-key").generate()

/** 외부 JWKS만 목업하고 Tomcat, 서명 검증, Redis, PostgreSQL은 실제로 실행한다. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration::class, HttpOidcConfiguration::class)
class SocialLoginHttpIntegrationTests(
    @Value("\${local.server.port}") private val port: Int,
    @Autowired private val mapper: JsonMapper,
    @Autowired private val redisContainer: RedisContainer,
) {
    private val client = HttpClient.newHttpClient()

    @Test
    fun signupRefreshLogoutAndWithdrawalOverRealHttp() {
        val loginBody = mapOf("provider" to "GOOGLE", "idToken" to idToken())
        val login = request("/api/v1/auth/login", loginBody)
        assertThat(login.first).isEqualTo(200)
        assertThat(login.second.path("data").path("status").asString()).isEqualTo("SIGNUP_REQUIRED")

        val signup = request("/api/v1/users", mapOf("signupToken" to login.second.path("data").path("signupToken").asString(), "nickname" to "HTTP 수달"))
        assertThat(signup.first).isEqualTo(201)
        val access = signup.second.path("data").path("accessToken").asString()
        val me = request("/api/v1/users/me", null, access)
        assertThat(me.first).isEqualTo(200)
        assertThat(me.second.path("data").path("id").asString()).hasSize(13)

        val refreshed = request("/api/v1/auth/refresh", mapOf("refreshToken" to signup.second.path("data").path("refreshToken").asString()))
        assertThat(refreshed.first).isEqualTo(200)
        val refreshedAccess = refreshed.second.path("data").path("accessToken").asString()
        assertThat(request("/api/v1/auth/logout", emptyMap<String, String>(), refreshedAccess).first).isEqualTo(200)
        assertThat(request("/api/v1/users/me", null, refreshedAccess).first).isEqualTo(401)

        val signedIn = request("/api/v1/auth/login", mapOf("provider" to "GOOGLE", "idToken" to idToken()))
        val secondAccess = signedIn.second.path("data").path("tokens").path("accessToken").asString()
        val withdrawal = request("/api/v1/users/me/withdrawal", mapOf("reason" to "NOT_USING", "confirmed" to true), secondAccess)
        assertThat(withdrawal.first).isEqualTo(200)
        assertThat(withdrawal.second.path("data").path("revocationStatus").asString()).isEqualTo("NOT_REQUIRED")
        assertThat(request("/api/v1/users/me", null, secondAccess).first).isEqualTo(401)
    }

    @Test
    fun invalidSignatureIsRejectedOverRealHttp() {
        val forgedKey = RSAKeyGenerator(2048).keyID(httpSigningKey.keyID).generate()
        val response = request("/api/v1/auth/login", mapOf("provider" to "GOOGLE", "idToken" to idToken(signingKey = forgedKey)))
        assertThat(response.first).isEqualTo(401)
        assertThat(response.second.path("code").asString()).isEqualTo("INVALID_ID_TOKEN")
    }

    @Test
    fun existingMemberCanLoginRefreshAndLogoutWhileRedisIsUnavailable() {
        val login = request("/api/v1/auth/login", mapOf("provider" to "GOOGLE", "idToken" to idToken(subject = "redis-outage-user")))
        val signup = request("/api/v1/users", mapOf("signupToken" to login.second.path("data").path("signupToken").asString(), "nickname" to "장애 확인 수달"))
        assertThat(signup.first).isEqualTo(201)

        // 실제 Redis를 멈춰 가입 저장소가 우연히 호출되어도 테스트가 성공하지 못하게 한다.
        redisContainer.dockerClient.pauseContainerCmd(redisContainer.containerId).exec()
        try {
            val signedIn = request("/api/v1/auth/login", mapOf("provider" to "GOOGLE", "idToken" to idToken(subject = "redis-outage-user")))
            assertThat(signedIn.first).isEqualTo(200)
            assertThat(signedIn.second.path("data").path("status").asString()).isEqualTo("SIGNED_IN")
            val tokens = signedIn.second.path("data").path("tokens")
            assertThat(request("/api/v1/users/me", null, tokens.path("accessToken").asString()).first).isEqualTo(200)

            val refreshed = request("/api/v1/auth/refresh", mapOf("refreshToken" to tokens.path("refreshToken").asString()))
            assertThat(refreshed.first).isEqualTo(200)
            val accessToken = refreshed.second.path("data").path("accessToken").asString()
            assertThat(request("/api/v1/auth/logout", emptyMap<String, String>(), accessToken).first).isEqualTo(200)
            assertThat(request("/api/v1/users/me", null, accessToken).first).isEqualTo(401)

            val newMember = request("/api/v1/auth/login", mapOf("provider" to "GOOGLE", "idToken" to idToken(subject = "new-user-during-outage")))
            assertThat(newMember.first).isEqualTo(503)
            assertThat(newMember.second.path("code").asString()).isEqualTo("AUTH_STORAGE_UNAVAILABLE")
        } finally {
            redisContainer.dockerClient.unpauseContainerCmd(redisContainer.containerId).exec()
        }
    }

    private fun request(
        path: String,
        body: Any?,
        accessToken: String? = null,
    ): Pair<Int, JsonNode> {
        val builder = HttpRequest.newBuilder(URI("http://127.0.0.1:$port$path"))
        if (accessToken != null) builder.header("Authorization", "Bearer " + accessToken)
        if (body == null) builder.GET() else
            builder.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
        val response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
        return response.statusCode() to mapper.readTree(response.body())
    }

    private fun idToken(
        subject: String = "http-user",
        signingKey: RSAKey = httpSigningKey,
    ): String {
        val claims = JWTClaimsSet.Builder().issuer("https://accounts.google.com").subject(subject)
            .audience("http-google-app")
            .issueTime(Date.from(Instant.now())).expirationTime(Date.from(Instant.now().plusSeconds(300))).build()
        return SignedJWT(JWSHeader.Builder(JWSAlgorithm.RS256).keyID(httpSigningKey.keyID).build(), claims)
            .apply { sign(RSASSASigner(signingKey)) }.serialize()
    }
}

@TestConfiguration(proxyBeanMethods = false)
class HttpOidcConfiguration {
    @Bean
    @Primary
    fun httpTestVerifier(): SocialTokenVerifier {
        val restTemplate = RestTemplate()
        val server = MockRestServiceServer.bindTo(restTemplate).build()
        server.expect(ExpectedCount.manyTimes(), requestTo("https://www.googleapis.com/oauth2/v3/certs"))
            .andRespond(withSuccess(JWKSet(httpSigningKey.toPublicJWK()).toString(), MediaType.APPLICATION_JSON))
        return SocialTokenVerifier(OAuthProperties(google = OAuthProperties.Provider(listOf("http-google-app"))), restTemplate)
    }
}
