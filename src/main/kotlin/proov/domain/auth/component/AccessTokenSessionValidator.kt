package proov.domain.auth.component

import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.OAuth2ErrorCodes
import org.springframework.security.oauth2.core.OAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.stereotype.Component
import proov.domain.auth.repository.RefreshTokenRepository
import proov.global.auth.jwt.components.AccessTokenClaims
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
        // sid는 Proov가 로그인 한 번에 부여하는 세션 ID다. 재발급한 Access Token도 같은 sid를 사용한다.
        val sessionId = token.getClaimAsString(AccessTokenClaims.SESSION_ID)
        val userId = token.subject

        // Proov Access Token은 token_type이 access여야 보호 API 인증에 사용할 수 있다.
        if (token.getClaimAsString(AccessTokenClaims.TOKEN_TYPE) != AccessTokenClaims.ACCESS) {
            return invalidToken()
        }

        // 회원과 로그인 식별자가 모두 있어야 해당 로그인 상태를 확인할 수 있다.
        if (sessionId.isNullOrBlank() || userId.isNullOrBlank()) {
            return invalidToken()
        }

        // JWT 서명 검증 후에도 DB에서 sub의 회원이 존재하는지 확인한다.
        // 같은 회원과 세션(sid)에 아직 쓰지 않았고, 폐기 시각이 없고, 만료 시각이 미래인 Refresh Token이 하나 이상 있어야 한다.
        val isSessionActive = try {
            refreshTokenRepository.isSessionActive(
                sessionId,
                userId,
                clock.instant(),
            )
        } catch (exception: RuntimeException) {
            // Bearer 필터가 서버 오류를 공통 예외 처리기로 넘길 수 있도록 조회 실패 원인을 보존한다.
            throw OAuth2AuthenticationException(
                OAuth2Error(OAuth2ErrorCodes.SERVER_ERROR),
                "로그인 세션 조회 실패",
                exception,
            )
        }

        // 세션이 유효하면 보호 API 요청을 계속 처리하고, 종료된 세션이면 컨트롤러에 도달하기 전에 401 INVALID_TOKEN을 반환한다.
        return if (isSessionActive) {
            OAuth2TokenValidatorResult.success()
        } else {
            invalidToken()
        }
    }

    private fun invalidToken(): OAuth2TokenValidatorResult {
        return OAuth2TokenValidatorResult.failure(
            OAuth2Error(ErrorCode.INVALID_TOKEN.name, "세션 검증 실패", null),
        )
    }
}
