package proov.fixtures

import com.navercorp.fixturemonkey.FixtureMonkey
import com.navercorp.fixturemonkey.kotlin.KotlinPlugin
import com.navercorp.fixturemonkey.kotlin.giveMeKotlinBuilder
import proov.domain.auth.dto.request.LoginRequest
import proov.domain.auth.dto.request.SignupRequest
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
): LoginRequest {
    return fixtureMonkey.giveMeKotlinBuilder<LoginRequest>()
        .setExp(LoginRequest::provider, provider)
        .setExp(LoginRequest::idToken, idToken)
        .sample()
}

fun signupRequestFixture(
    idToken: String,
    nickname: String = "성실한 수달",
    provider: String = SocialProvider.KAKAO.name,
): SignupRequest {
    return fixtureMonkey.giveMeKotlinBuilder<SignupRequest>()
        .setExp(SignupRequest::provider, provider)
        .setExp(SignupRequest::idToken, idToken)
        .setExp(SignupRequest::nickname, nickname)
        .sample()
}

fun signupRequestFixture(
    request: LoginRequest,
    nickname: String = "성실한 수달",
): SignupRequest {
    return signupRequestFixture(request.idToken, nickname, request.provider)
}
