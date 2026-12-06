package proov.domain.auth.dto

import proov.domain.user.enums.SocialProvider

// 서버에서 검증한 소셜 계정을 회원 조회와 저장에 전달한다. DB 엔티티나 가입 대기 저장소가 아니다.
class SignupIdentity private constructor(
    val provider: SocialProvider,
    val socialId: String,
) {
    companion object {
        fun of(
            provider: SocialProvider,
            socialId: String,
        ): SignupIdentity {
            return SignupIdentity(provider, socialId)
        }
    }
}
