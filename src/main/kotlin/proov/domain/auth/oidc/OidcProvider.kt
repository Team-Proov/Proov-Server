package proov.domain.auth.oidc

import proov.domain.user.enums.SocialProvider
import proov.global.config.OAuthProperties

/** 검증 서버와 발급자를 고정해 임의 URL 조회나 미승인 발급자의 토큰 사용을 막는다. */
enum class OidcProvider(
    val socialProvider: SocialProvider,
    val jwkSetUri: String,
    val issuers: Set<String>,
) {
    APPLE(
        socialProvider = SocialProvider.APPLE,
        jwkSetUri = "https://appleid.apple.com/auth/keys",
        issuers = setOf("https://appleid.apple.com"),
    ),
    KAKAO(
        socialProvider = SocialProvider.KAKAO,
        jwkSetUri = "https://kauth.kakao.com/.well-known/jwks.json",
        issuers = setOf("https://kauth.kakao.com"),
    ),
    GOOGLE(
        socialProvider = SocialProvider.GOOGLE,
        jwkSetUri = "https://www.googleapis.com/oauth2/v3/certs",
        issuers = setOf("https://accounts.google.com", "accounts.google.com"),
    ),
    ;

    fun clientIds(
        properties: OAuthProperties,
    ): List<String> {
        return when (this) {
            APPLE -> properties.apple.clientIds
            KAKAO -> properties.kakao.clientIds
            GOOGLE -> properties.google.clientIds
        }.filter { it.isNotBlank() }
    }
}
