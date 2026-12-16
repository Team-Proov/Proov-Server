package proov.domain.auth.dto.command

import proov.domain.user.enums.SocialProvider

class LoginCommand private constructor(
    val provider: SocialProvider,
    val idToken: String,
    val loginToken: String,

    // Apple 로그인에만 있다. 서버가 재발급 토큰으로 교환해 두었다가 회원탈퇴 때 연결 해제에 쓴다.
    val authorizationCode: String?,
) {
    companion object {
        fun of(
            provider: SocialProvider,
            idToken: String,
            loginToken: String,
            authorizationCode: String?,
        ): LoginCommand {
            return LoginCommand(provider, idToken, loginToken, authorizationCode)
        }
    }
}
