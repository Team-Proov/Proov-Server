package proov.fixtures

import com.navercorp.fixturemonkey.FixtureMonkey
import com.navercorp.fixturemonkey.kotlin.KotlinPlugin
import com.navercorp.fixturemonkey.kotlin.giveMeKotlinBuilder
import proov.domain.auth.dto.request.LoginRequest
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
    // 생성자 값만 채워 식별자는 실제 저장 시 Hibernate가 할당하도록 둔다.
    return fixtureMonkey.giveMeKotlinBuilder<User>()
        .setExp(User::socialProvider, provider)
        .setExp(User::socialId, socialId)
        .sample()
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
