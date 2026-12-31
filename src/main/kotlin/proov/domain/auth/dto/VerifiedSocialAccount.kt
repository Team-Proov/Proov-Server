package proov.domain.auth.dto

import proov.domain.user.enums.SocialProvider

// 소셜 ID 토큰의 서명과 필수 클레임 검증을 통과한 계정 정보다. 토큰 원문이나 가입 대기 상태를 담지 않는다.
class VerifiedSocialAccount private constructor(
    val provider: SocialProvider,

    // 검증한 ID 토큰의 sub다. 제공자와 함께 우리 회원을 찾는 데 사용한다.
    val socialId: String,

    // 검증한 ID 토큰의 aud다. Apple 인가 코드를 교환한 결과가 같은 앱의 것인지 대조할 때 사용한다.
    val clientId: String,
) {
    companion object {
        fun of(
            provider: SocialProvider,
            socialId: String,
            clientId: String,
        ): VerifiedSocialAccount {
            return VerifiedSocialAccount(provider, socialId, clientId)
        }
    }
}
