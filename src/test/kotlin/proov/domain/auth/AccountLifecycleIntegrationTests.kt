package proov.domain.auth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.anyString
import org.mockito.Mockito.doThrow
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import proov.TestcontainersConfiguration
import proov.domain.auth.oidc.SocialTokenVerifier
import proov.domain.auth.token.OpaqueTokens
import proov.domain.user.enums.SocialProvider
import proov.global.auth.jwt.components.AccessTokenGenerator
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration::class, AccountClockConfiguration::class)
class AccountLifecycleIntegrationTests(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val redisTemplate: StringRedisTemplate,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val clock: AccountTestClock,
) {
    @MockitoBean
    private lateinit var socialTokenVerifier: SocialTokenVerifier

    @MockitoSpyBean
    private lateinit var accessTokenGenerator: AccessTokenGenerator

    @BeforeEach
    fun setUp() {
        clock.set(Instant.now())
        jdbcTemplate.update("delete from refresh_tokens")
        jdbcTemplate.update("delete from user_withdrawals")
        jdbcTemplate.update("delete from users")
        redisTemplate.keys("auth:signup:*").takeIf { it.isNotEmpty() }?.let(redisTemplate::delete)
    }

    @Test
    fun unknownAccountGetsAnOpaqueRedisSignupTokenWithoutCreatingUser() {
        val loginData = login("new-account").path("data")
        val signupToken = loginData.path("signupToken").asString()
        assertThat(loginData.path("status").asString()).isEqualTo("SIGNUP_REQUIRED")
        assertThat(loginData.has("tokens")).isFalse()
        assertThat(signupToken).hasSize(43).doesNotContain(".")
        assertThat(countUsers()).isZero()
        val redisKey = "auth:signup:" + OpaqueTokens.hash(signupToken)
        assertThat(redisTemplate.getExpire(redisKey)).isBetween(1L, 600L)
        assertThat(redisTemplate.hasKey("auth:signup:" + signupToken)).isFalse()
    }

    @Test
    fun signupCreatesAThirteenCharacterIdAndAuthenticatesMe() {
        val tokens = signupAccount("new-account", "성실한 수달")
        val me = me(tokens.accessToken)
        assertThat(me.path("data").path("id").asString()).hasSize(13)
        assertThat(me.path("data").path("nickname").asString()).isEqualTo("성실한 수달")
        val columnLength = jdbcTemplate.queryForObject(
            "select character_maximum_length from information_schema.columns where table_name = 'users' and column_name = 'id'",
            Int::class.java,
        )
        assertThat(columnLength).isEqualTo(13)
        assertThat(countUsers()).isEqualTo(1)
    }

    @Test
    fun registeredAccountSignsInWithoutIssuingAnotherSignupToken() {
        signupAccount("known-account", "수달")
        val response = login("known-account")
        assertThat(response.path("data").path("status").asString()).isEqualTo("SIGNED_IN")
        assertThat(response.path("data").has("signupToken")).isFalse()
        assertThat(response.path("data").path("tokens").path("refreshToken").asString()).isNotBlank()
    }

    @Test
    fun invalidNicknameDoesNotConsumeTheSignupToken() {
        val signupToken = signupToken("new-account")
        val invalidResponse = signup(signupToken, "가".repeat(16))
        assertThat(invalidResponse.first).isEqualTo(400)
        assertThat(invalidResponse.second.path("code").asString()).isEqualTo("NICKNAME_LENGTH")
        assertThat(signup(signupToken, "다시 시도").first).isEqualTo(201)
    }

    @Test
    fun nicknameUniquenessUsesNormalizedComparisonAndAllowsRetry() {
        signupAccount("first-account", "ＦＯＯ")
        val signupToken = signupToken("second-account")
        val conflictResponse = signup(signupToken, "foo")
        assertThat(conflictResponse.first).isEqualTo(409)
        assertThat(conflictResponse.second.path("code").asString()).isEqualTo("NICKNAME_TAKEN")
        assertThat(signup(signupToken, "다른 닉네임").first).isEqualTo(201)
    }

    @Test
    fun simultaneousSignupForTheSameSocialAccountCreatesOnlyOneUser() {
        val firstSignupToken = signupToken("same-account")
        val secondSignupToken = signupToken("same-account")
        val statuses = parallel(
            { signup(firstSignupToken, "첫 닉네임").first },
            { signup(secondSignupToken, "둘째 닉네임").first },
        )
        assertThat(statuses).containsExactlyInAnyOrder(201, 409)
        assertThat(countUsers()).isEqualTo(1)
        assertThat(jdbcTemplate.queryForObject("select count(*) from refresh_tokens", Int::class.java)).isEqualTo(1)
    }

    @Test
    fun refreshRotatesTheTokenAndStoresOnlyTheHash() {
        val tokens = signupAccount("refresh-account", "수달")
        val response = refresh(tokens.refreshToken)
        assertThat(response.first).isEqualTo(200)
        val rotatedTokens = tokens(response.second.path("data"))
        assertThat(rotatedTokens.refreshToken).isNotEqualTo(tokens.refreshToken)
        val storedHash = jdbcTemplate.queryForList("select token_hash from refresh_tokens", String::class.java)
        assertThat(storedHash).contains(OpaqueTokens.hash(tokens.refreshToken), OpaqueTokens.hash(rotatedTokens.refreshToken))
        assertThat(storedHash).doesNotContain(tokens.refreshToken, rotatedTokens.refreshToken)
        assertThat(me(rotatedTokens.accessToken).path("status").asInt()).isEqualTo(200)
    }

    @Test
    fun simultaneousRefreshIssuesOnlyOneReplacement() {
        val tokens = signupAccount("refresh-race", "수달")
        val statuses = parallel(
            { refresh(tokens.refreshToken).first },
            { refresh(tokens.refreshToken).first },
        )
        assertThat(statuses).containsExactlyInAnyOrder(200, 409)
    }

    @Test
    fun reuseAfterGraceCommitsFamilyRevocationEvenThoughTheResponseIsUnauthorized() {
        val originalTokens = signupAccount("reuse-account", "수달")
        val rotatedTokens = tokens(refresh(originalTokens.refreshToken).second.path("data"))
        clock.advance(Duration.ofSeconds(11))
        val reuseResponse = refresh(originalTokens.refreshToken)
        assertThat(reuseResponse.first).isEqualTo(401)
        assertThat(reuseResponse.second.path("code").asString()).isEqualTo("REFRESH_TOKEN_REUSED")
        assertThat(refresh(rotatedTokens.refreshToken).first).isEqualTo(401)
        assertThat(me(rotatedTokens.accessToken).path("status").asInt()).isEqualTo(401)
    }

    @Test
    fun logoutImmediatelyBlocksItsAccessAndRefreshButKeepsOtherSessions() {
        val firstSession = signupAccount("logout-account", "수달")
        val secondSession = tokens(login("logout-account").path("data").path("tokens"))
        val response = mockMvc.perform(post("/api/v1/auth/logout").header("Authorization", "Bearer " + firstSession.accessToken))
            .andReturn().response
        assertThat(response.status).isEqualTo(200)
        assertThat(me(firstSession.accessToken).path("status").asInt()).isEqualTo(401)
        assertThat(refresh(firstSession.refreshToken).first).isEqualTo(401)
        assertThat(me(secondSession.accessToken).path("status").asInt()).isEqualTo(200)
        assertThat(refresh(secondSession.refreshToken).first).isEqualTo(200)
    }

    @Test
    fun withdrawalSoftDeletesAnonymizesAndRevokesAllSessions() {
        val firstSession = signupAccount("withdraw-account", "수달")
        val originalUserId = me(firstSession.accessToken).path("data").path("id").asString()
        val secondSession = tokens(login("withdraw-account").path("data").path("tokens"))
        assertThat(withdraw(firstSession.accessToken, "NOT_USING", null, true).first).isEqualTo(200)
        val userRow = jdbcTemplate.queryForMap("select * from users where id = ?", originalUserId)
        assertThat(userRow["deleted_at"]).isNotNull()
        assertThat(userRow["social_id"]).isNull()
        assertThat(userRow["nickname_key"]).isNull()
        assertThat(userRow["nickname"]).isEqualTo("탈퇴한 사용자")
        assertThat(me(secondSession.accessToken).path("status").asInt()).isEqualTo(401)
        assertThat(refresh(firstSession.refreshToken).first).isEqualTo(401)
        assertThat(refresh(secondSession.refreshToken).first).isEqualTo(401)

        val rejoinedTokens = signupAccount("withdraw-account", "수달")
        assertThat(me(rejoinedTokens.accessToken).path("data").path("id").asString()).isNotEqualTo(originalUserId)
        assertThat(countUsers()).isEqualTo(2)
    }

    @Test
    fun withdrawalRequiresConfirmationAndOtherRequiresText() {
        val tokens = signupAccount("withdraw-validation", "수달")
        assertThat(withdraw(tokens.accessToken, "NOT_USING", null, false).first).isEqualTo(400)
        assertThat(withdraw(tokens.accessToken, "OTHER", " ", true).first).isEqualTo(400)
        assertThat(withdraw(tokens.accessToken, "NOT_USING", "불필요한 서술", true).first).isEqualTo(400)
        assertThat(me(tokens.accessToken).path("status").asInt()).isEqualTo(200)
        assertThat(withdraw(tokens.accessToken, "other", "  서비스 개선 의견  ", true).first).isEqualTo(200)
        assertThat(jdbcTemplate.queryForObject("select detail from user_withdrawals", String::class.java)).isEqualTo("서비스 개선 의견")
    }

    @Test
    fun oldSignupTokenCannotBeReplayedAfterCleanupFailureAndWithdrawal() {
        val signupToken = signupToken("cleanup-account")
        val key = "auth:signup:" + OpaqueTokens.hash(signupToken)
        val serializedIdentity = redisTemplate.opsForValue().get(key)
        val tokens = tokens(signup(signupToken, "수달").second.path("data"))
        redisTemplate.opsForValue().set(key, requireNotNull(serializedIdentity), Duration.ofMinutes(10))
        assertThat(withdraw(tokens.accessToken, "NOT_USING", null, true).first).isEqualTo(200)
        val replayResponse = signup(signupToken, "다른 수달")
        assertThat(replayResponse.first).isEqualTo(409)
        assertThat(replayResponse.second.path("code").asString()).isEqualTo("ALREADY_SIGNED_UP")
        assertThat(countUsers()).isEqualTo(1)
    }

    @Test
    fun expiredRedisSignupTokenCannotCreateAUser() {
        val signupToken = signupToken("expired-signup")
        redisTemplate.expire("auth:signup:" + OpaqueTokens.hash(signupToken), Duration.ZERO)
        val response = signup(signupToken, "수달")
        assertThat(response.first).isEqualTo(401)
        assertThat(response.second.path("code").asString()).isEqualTo("SIGNUP_TOKEN_INVALID")
        assertThat(countUsers()).isZero()
    }

    @Test
    fun failedTokenIssuanceRollsBackUserAndSessionWithoutConsumingSignupToken() {
        val signupToken = signupToken("rollback-account")
        doThrow(IllegalStateException("발급 실패 테스트")).`when`(accessTokenGenerator).generate(anyString(), anyString())
        val response = signup(signupToken, "수달")
        assertThat(response.first).isEqualTo(500)
        assertThat(countUsers()).isZero()
        assertThat(jdbcTemplate.queryForObject("select count(*) from refresh_tokens", Int::class.java)).isZero()
        assertThat(redisTemplate.hasKey("auth:signup:" + OpaqueTokens.hash(signupToken))).isTrue()
    }

    @Test
    fun swaggerExposesWithdrawalEnumsAndNullableSignupFields() {
        val response = mockMvc.perform(get("/v3/api-docs")).andReturn().response
        assertThat(response.status).isEqualTo(200)
        val schemas = jsonMapper.readTree(response.contentAsString).path("components").path("schemas")
        val reasonSchema = schemas.path("WithdrawalRequest").path("properties").path("reason")
        assertThat(reasonSchema.path("enum").toString()).contains("NOT_USING", "VERIFICATION_INCONVENIENT", "FREQUENT_ERRORS", "OTHER")
        val signupTokenSchema = schemas.path("LoginResponse").path("properties").path("signupToken").toString()
        assertThat(signupTokenSchema).contains("null")
    }

    private fun login(
        identity: String,
    ): JsonNode {
        given(socialTokenVerifier.verify(SocialProvider.KAKAO, identity)).willReturn(identity)
        val response = postJson("/api/v1/auth/login", mapOf("provider" to "KAKAO", "idToken" to identity))
        assertThat(response.first).isEqualTo(200)
        return response.second
    }

    private fun signupToken(
        identity: String,
    ): String {
        return login(identity).path("data").path("signupToken").asString()
    }

    private fun signupAccount(
        identity: String,
        nickname: String,
    ): TestTokens {
        val response = signup(signupToken(identity), nickname)
        assertThat(response.first).isEqualTo(201)
        return tokens(response.second.path("data"))
    }

    private fun signup(
        signupToken: String,
        nickname: String,
    ): Pair<Int, JsonNode> {
        return postJson("/api/v1/users", mapOf("signupToken" to signupToken, "nickname" to nickname))
    }

    private fun refresh(
        refreshToken: String,
    ): Pair<Int, JsonNode> {
        return postJson("/api/v1/auth/refresh", mapOf("refreshToken" to refreshToken))
    }

    private fun withdraw(
        accessToken: String,
        reason: String,
        detail: String?,
        confirmed: Boolean,
    ): Pair<Int, JsonNode> {
        return postJson("/api/v1/users/me/withdrawal", mapOf("reason" to reason, "detail" to detail, "confirmed" to confirmed), accessToken)
    }

    private fun me(
        accessToken: String,
    ): JsonNode {
        val response = mockMvc.perform(get("/api/v1/users/me").header("Authorization", "Bearer " + accessToken)).andReturn().response
        return jsonMapper.readTree(response.contentAsString)
    }

    private fun postJson(
        path: String,
        body: Any,
        accessToken: String? = null,
    ): Pair<Int, JsonNode> {
        val request = post(path).contentType(MediaType.APPLICATION_JSON).content(jsonMapper.writeValueAsString(body))
        if (accessToken != null) request.header("Authorization", "Bearer " + accessToken)
        val response = mockMvc.perform(request).andReturn().response
        return response.status to jsonMapper.readTree(response.contentAsString)
    }

    private fun tokens(
        data: JsonNode,
    ): TestTokens {
        return TestTokens(data.path("accessToken").asString(), data.path("refreshToken").asString())
    }

    private fun countUsers(): Int {
        return requireNotNull(jdbcTemplate.queryForObject("select count(*) from users", Int::class.java))
    }

    private fun parallel(
        firstRequest: () -> Int,
        secondRequest: () -> Int,
    ): List<Int> {
        val executor = Executors.newFixedThreadPool(2)
        try {
            return executor.invokeAll(listOf(Callable(firstRequest), Callable(secondRequest)))
                .map { it.get(15, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
    }

    private data class TestTokens(
        val accessToken: String,
        val refreshToken: String,
    )
}

class AccountTestClock : Clock() {
    private val instant = AtomicReference(Instant.now())
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId): Clock = this
    override fun instant(): Instant = instant.get()
    fun set(value: Instant) { instant.set(value) }
    fun advance(duration: Duration) { instant.updateAndGet { it.plus(duration) } }
}

@TestConfiguration(proxyBeanMethods = false)
class AccountClockConfiguration {
    @Bean
    @Primary
    fun accountClock(): AccountTestClock = AccountTestClock()
}
