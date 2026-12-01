package proov.global.auth.jwt.components

import org.springframework.dao.DataAccessException
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.OAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.stereotype.Component
import proov.domain.auth.repository.RefreshTokenRepository
import proov.global.exception.ErrorCode
import java.time.Clock

@Component
class AccessTokenSessionValidator(
    private val refreshTokenRepository: RefreshTokenRepository,
    private val clock: Clock,
) : OAuth2TokenValidator<Jwt> {
    override fun validate(
        token: Jwt,
    ): OAuth2TokenValidatorResult {
        val sessionId = token.getClaimAsString(AccessTokenGenerator.SESSION_ID)
        val userId = token.subject
        if (token.getClaimAsString("token_type") != "access" || sessionId.isNullOrBlank() || userId.isNullOrBlank()) {
            return failure(ErrorCode.INVALID_TOKEN.name)
        }
        // JWT 만료 전에도 로그아웃·탈퇴가 반영되도록 서버의 활성 세션을 확인한다.
        val active = try {
            refreshTokenRepository.isSessionActive(sessionId, userId, clock.instant())
        } catch (exception: DataAccessException) {
            // 저장소 장애를 잘못된 토큰으로 오인하지 않되 인증을 허용하지 않는다.
            return failure(ErrorCode.AUTH_STORAGE_UNAVAILABLE.name)
        }
        return if (active) OAuth2TokenValidatorResult.success() else failure(ErrorCode.INVALID_TOKEN.name)
    }

    private fun failure(
        code: String,
    ): OAuth2TokenValidatorResult {
        return OAuth2TokenValidatorResult.failure(OAuth2Error(code, "세션 검증 실패", null))
    }
}
