package proov.domain.auth.dto.response

import com.fasterxml.jackson.annotation.JsonInclude

@JsonInclude(JsonInclude.Include.NON_NULL)
class LoginResponse private constructor(
    val tokens: TokenResponse?,
) {
    // 로그인 토큰이 없으면 앱이 닉네임 화면으로 이동한다. 아직 회원은 저장하지 않는다.
    val isCompletedSignUp: Boolean
        get() = tokens != null

    companion object {
        fun signedIn(
            tokens: TokenResponse,
        ): LoginResponse {
            return LoginResponse(tokens)
        }

        fun signupRequired(): LoginResponse {
            return LoginResponse(null)
        }
    }
}
