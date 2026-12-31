package proov.fixtures

import com.navercorp.fixturemonkey.FixtureMonkey
import com.navercorp.fixturemonkey.kotlin.KotlinPlugin
import com.navercorp.fixturemonkey.kotlin.giveMeKotlinBuilder
import proov.domain.auth.dto.request.LoginRequest
import proov.domain.user.dto.request.SignUpRequest
import proov.domain.user.enums.SocialProvider

private val fixtureMonkey = FixtureMonkey.builder()
    .plugin(KotlinPlugin())
    .defaultNotNull(true)
    .build()

fun loginRequestFixture(
    idToken: String,
    provider: String = SocialProvider.KAKAO.name,
    loginToken: String = UNISSUED_LOGIN_TOKEN,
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
        .sample()
}

fun signUpRequestFixture(
    idToken: String,
    nickname: String = "성실한 수달",
    provider: String = SocialProvider.KAKAO.name,
    loginToken: String = UNISSUED_LOGIN_TOKEN,
    timeZone: String? = null,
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
            SignUpRequest::timeZone,
            timeZone,
        )
        .sample()
}

// 앱은 로그인에 보낸 소셜 ID 토큰과 loginToken을 회원가입에도 그대로 보낸다.
fun signUpRequestFixture(
    request: LoginRequest,
    nickname: String = "성실한 수달",
    timeZone: String? = null,
): SignUpRequest {
    return signUpRequestFixture(request.idToken, nickname, request.provider, request.loginToken, timeZone)
}

// 로그인 시작 API를 거치지 않은 요청에 넣는 값이다. 서버가 발급한 적이 없어 로그인 시도 조회에서 거절된다.
const val UNISSUED_LOGIN_TOKEN = "unissued-login-token"
