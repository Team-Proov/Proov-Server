package proov.global.auth.jwt.components

import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.OAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtTimestampValidator
import java.time.Instant

/**
 * 만료된 토큰을 다른 검증 실패와 구분해 클라이언트가 재발급을 요청할 수 있게 한다.
 */
class AccessTokenExpiryValidator : OAuth2TokenValidator<Jwt> {
    private val timestampValidator = JwtTimestampValidator().apply { setAllowEmptyExpiryClaim(false) }

    override fun validate(
        token: Jwt,
    ): OAuth2TokenValidatorResult {
        // exp·nbf와 허용 시간 오차를 검증한다.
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
