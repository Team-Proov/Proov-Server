package proov.fixtures

import com.navercorp.fixturemonkey.FixtureMonkey
import com.navercorp.fixturemonkey.kotlin.KotlinPlugin
import com.navercorp.fixturemonkey.kotlin.giveMeKotlinBuilder
import proov.domain.auth.dto.request.LoginRequest
import proov.domain.auth.dto.request.SignUpRequest
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider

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
    loginToken: String = UNISSUED_LOGIN_TOKEN,
    authorizationCode: String? = defaultAuthorizationCode(provider),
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
            authorizationCode,
        )
        .sample()
}

fun signUpRequestFixture(
    idToken: String,
    nickname: String = "성실한 수달",
    provider: String = SocialProvider.KAKAO.name,
    loginToken: String = UNISSUED_LOGIN_TOKEN,
    authorizationCode: String? = defaultAuthorizationCode(provider),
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

// 앱은 로그인에 보낸 소셜 ID 토큰과 loginToken, Apple 인가 코드를 회원가입에도 그대로 보낸다.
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

// Apple만 인가 코드를 함께 보낸다. 교환 결과는 각 테스트가 Apple 토큰 엔드포인트의 응답으로 정하므로 값 자체는 의미가 없다.
private fun defaultAuthorizationCode(
    provider: String,
): String? {
    if (provider.equals(SocialProvider.APPLE.name, ignoreCase = true)) {
        return "integration-authorization-code"
    }

    return null
}

// 로그인 시작 API를 거치지 않은 요청에 넣는 값이다. 서버가 발급한 적이 없어 로그인 시도 조회에서 거절된다.
const val UNISSUED_LOGIN_TOKEN = "unissued-login-token"
