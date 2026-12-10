package proov.global.auth.jwt.components

object AccessTokenClaims {
    // 같은 로그인에서 회전한 토큰들을 묶는 식별자다. 서명한 JWT에만 넣고 검증기와 같은 키를 쓴다.
    const val SESSION_ID = "sid"

    // ID 토큰 등 다른 목적의 토큰을 Access Token으로 받아들이지 않도록 용도를 구분한다.
    const val TOKEN_TYPE = "token_type"

    const val ACCESS = "access"
}
