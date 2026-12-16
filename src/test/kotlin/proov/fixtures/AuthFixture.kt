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
        .sample()
}

fun signUpRequestFixture(
    idToken: String,
    nickname: String = "성실한 수달",
    provider: String = SocialProvider.KAKAO.name,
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
        // 선택 값인 기기 시간대는 임의 문자열로 채우지 않고 생략한 요청으로 만든다.
        .setNullExp(SignUpRequest::timeZone)
        .sample()
}

fun signUpRequestFixture(
    request: LoginRequest,
    nickname: String = "성실한 수달",
): SignUpRequest {
    return signUpRequestFixture(request.idToken, nickname, request.provider)
}
