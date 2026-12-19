package proov.fixtures

import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider

fun userFixture(
    provider: SocialProvider = SocialProvider.KAKAO,
    socialId: String = "social-user",
    nickname: String = "테스트 회원",
): User {
    return User.create(provider, socialId, nickname)
}
