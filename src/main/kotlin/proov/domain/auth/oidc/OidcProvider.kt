package proov.domain.auth.oidc

import proov.domain.user.enums.SocialProvider
import proov.global.config.OAuthProperties

// 소셜 로그인 제공자별 신뢰 기준이다. 임의 URL을 조회하지 않도록 공개키 주소와 허용 발급자를 코드로 고정한다.
enum class OidcProvider(
    val socialProvider: SocialProvider,

    // JWK 하나가 아니라 공개 검증 키 목록인 JWKS를 받는 주소다.
    val jwkSetUri: String,

    // ID 토큰의 iss가 이 목록에 있어야 선택한 제공자가 발급한 토큰으로 인정한다.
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
