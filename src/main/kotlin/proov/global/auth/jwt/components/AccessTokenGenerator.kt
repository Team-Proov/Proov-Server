package proov.global.auth.jwt.components

import org.springframework.security.oauth2.jose.jws.MacAlgorithm
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.stereotype.Component
import proov.global.auth.jwt.dto.TokenDto
import proov.global.config.JwtProperties
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit

// 보호 API 호출에 쓸 Proov Access JWT를 발급한다. 제공자의 ID 토큰이나 재발급용 Refresh Token은 만들지 않는다.
@Component
class AccessTokenGenerator(
    private val jwtEncoder: JwtEncoder,
    private val properties: JwtProperties,
    private val clock: Clock,
) {
    fun generate(
        userId: String,
        sessionId: String,
        sessionExpiresAt: Instant,
    ): TokenDto {
        val issuedAt = clock.instant()
        val configuredExpiresAt = issuedAt.plus(properties.accessTokenTtl)

        // JWT가 DB의 로그인 만료보다 오래 유효하다고 앱에 안내하지 않도록 상한을 적용한다.
        // exp는 초 단위이므로 응답의 만료 시각도 같은 정밀도로 맞춘다.
        val accessTokenExpiresAt = minOf(configuredExpiresAt, sessionExpiresAt)
            .truncatedTo(ChronoUnit.SECONDS)

        // sub에는 소셜 계정 번호가 아닌 Proov 회원 IDX를 넣어 이후 요청에서 우리 회원을 식별한다.
        val claims = JwtClaimsSet.builder()
            .issuer(properties.issuer)
            .subject(userId)
            .claim(AccessTokenClaims.SESSION_ID, sessionId)
            .claim(AccessTokenClaims.TOKEN_TYPE, AccessTokenClaims.ACCESS)
            .issuedAt(issuedAt)
            .expiresAt(accessTokenExpiresAt)
            .build()

        // 외부 ID 토큰을 그대로 돌려주지 않고 Proov의 비밀키로 서명한 별도 JWT를 발급한다.
        val header = JwsHeader.with(MacAlgorithm.HS256).build()
        val accessTokenValue = jwtEncoder.encode(
            JwtEncoderParameters.from(header, claims),
        ).tokenValue

        return TokenDto.of(accessTokenValue, accessTokenExpiresAt)
    }
}
