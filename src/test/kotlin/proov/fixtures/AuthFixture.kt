package proov.fixtures

import com.navercorp.fixturemonkey.FixtureMonkey
import com.navercorp.fixturemonkey.kotlin.KotlinPlugin
import com.navercorp.fixturemonkey.kotlin.giveMeKotlinBuilder
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jwt.JWTClaimsSet
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import proov.domain.auth.dto.request.LoginRequest
import proov.domain.auth.dto.request.SignUpRequest
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import tools.jackson.databind.json.JsonMapper

private val fixtureMonkey = FixtureMonkey.builder()
    .plugin(KotlinPlugin())
    .defaultNotNull(true)
    .build()

fun userFixture(
    provider: SocialProvider = SocialProvider.KAKAO,
    socialId: String = "social-user",
): User {
    return User.create(provider, socialId, "테스트 회원", "테스트 회원")
}

fun loginRequestFixture(
    idToken: String,
    provider: String = SocialProvider.KAKAO.name,
    loginToken: String = "invalid-login-attempt",
): LoginRequest {
    return fixtureMonkey.giveMeKotlinBuilder<LoginRequest>()
        .setExp(
            LoginRequest::provider,
            provider,
        )
        .setExp(
            LoginRequest::idToken,
            idToken,
        )
        .setExp(
            LoginRequest::loginToken,
            loginToken,
        )
        .setExp(
            LoginRequest::authorizationCode,
            if (provider.equals(
                "APPLE",
                ignoreCase = true,
            )
            ) {
                "integration-authorization-code"
            } else {
                null
            },
        )
        .sample()
}

// 운영과 같은 시작 API를 먼저 호출하고, 받은 nonce를 포함한 ID 토큰을 테스트 키로 서명한다.
fun loginWithChallengeRequestFixture(
    mockMvc: MockMvc,
    jsonMapper: JsonMapper,
    tokens: OidcTokenFixture,
    provider: SocialProvider = SocialProvider.KAKAO,
    socialId: String = "social-user",
    providerValue: String = provider.name,
    idTokenOverride: String? = null,
    algorithm: JWSAlgorithm = JWSAlgorithm.RS256,
    customize: JWTClaimsSet.Builder.() -> Unit = {},
): LoginRequest {
    val response = mockMvc.post("/api/v1/auth/login/start") {
        contentType = MediaType.APPLICATION_JSON
        content = jsonMapper.writeValueAsString(mapOf("provider" to provider.name))
    }.andReturn().response
    check(response.status == 200) { "로그인 시작 API 실패: ${response.status}" }
    val challenge = jsonMapper.readTree(response.contentAsString).path("data")
    val idToken = idTokenOverride ?: tokens.idToken(
        provider,
        socialId,
        algorithm = algorithm,
    ) {
        claim(
            "nonce",
            challenge.path("nonce").asString(),
        )
        customize()
    }

    return loginRequestFixture(
        idToken,
        providerValue,
        challenge.path("loginToken").asString(),
    )
}

fun signUpRequestFixture(
    idToken: String,
    nickname: String = "성실한 수달",
    provider: String = SocialProvider.KAKAO.name,
    loginToken: String = "invalid-login-attempt",
    authorizationCode: String? = null,
): SignUpRequest {
    return fixtureMonkey.giveMeKotlinBuilder<SignUpRequest>()
        .setExp(
            SignUpRequest::provider,
            provider,
        )
        .setExp(
            SignUpRequest::idToken,
            idToken,
        )
        .setExp(
            SignUpRequest::nickname,
            nickname,
        )
        .setExp(
            SignUpRequest::loginToken,
            loginToken,
        )
        .setExp(
            SignUpRequest::authorizationCode,
            authorizationCode,
        )
        .sample()
}

fun signUpRequestFixture(
    request: LoginRequest,
    nickname: String = "성실한 수달",
): SignUpRequest {
    return signUpRequestFixture(
        request.idToken,
        nickname,
        request.provider,
        request.loginToken,
        request.authorizationCode,
    )
}
