package proov.domain.auth.dto

import proov.domain.user.enums.SocialProvider

// 소셜 ID 토큰의 서명과 필수 클레임 검증을 통과한 계정 정보다. 토큰 원문이나 가입 대기 상태를 담지 않는다.
class VerifiedSocialAccount private constructor(
    val provider: SocialProvider,

    // 검증한 ID 토큰의 sub다. 제공자와 함께 우리 회원을 찾는 데 사용한다.
    val socialId: String,
) {
    companion object {
        fun of(
            provider: SocialProvider,
            socialId: String,
        ): VerifiedSocialAccount {
            return VerifiedSocialAccount(provider, socialId)
        }
    }
}
