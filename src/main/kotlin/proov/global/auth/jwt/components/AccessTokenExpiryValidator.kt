package proov.global.auth.jwt.components

import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.OAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtTimestampValidator
import java.time.Instant

// JwtDecoder에 조합하는 시간 검증기다. JWT 파싱과 서명 검증을 다시 구현하지 않고 Spring 검증을 확장한다.
// 일반적인 검증 실패와 만료를 구분해야 앱이 재로그인 대신 토큰 재발급을 선택할 수 있어 별도로 뒀다.
class AccessTokenExpiryValidator : OAuth2TokenValidator<Jwt> {
    private val timestampValidator = JwtTimestampValidator().apply { setAllowEmptyExpiryClaim(false) }

    override fun validate(
        token: Jwt,
    ): OAuth2TokenValidatorResult {
        // Spring의 exp, nbf와 허용 시간 오차 검증 결과를 먼저 사용한다.
        val timestampValidationResult = timestampValidator.validate(token)
        val expiresAt = token.expiresAt

        if (!timestampValidationResult.hasErrors() || expiresAt == null || Instant.now().isBefore(expiresAt)) {
            return timestampValidationResult
        }

        // 만료 오류만 구분해 앱이 재발급을 요청할 수 있게 한다.
        return OAuth2TokenValidatorResult.failure(OAuth2Error(EXPIRED_TOKEN, "만료된 토큰", null))
    }

    companion object {
        const val EXPIRED_TOKEN = "expired_token"
    }
}
