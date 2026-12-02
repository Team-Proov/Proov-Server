package proov.global.auth.jwt.components

import org.springframework.security.oauth2.jose.jws.MacAlgorithm
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.stereotype.Component
import proov.global.auth.jwt.config.JwtProperties
import proov.global.auth.jwt.dto.TokenDto
import java.time.Clock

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
    ): TokenDto {
        // 같은 발급 시각을 기준으로 iat와 exp를 계산한다.
        val issuedAt = clock.instant()
        val expiresAt = issuedAt.plus(properties.accessTokenTtl)

        // sub에는 소셜 계정 번호가 아닌 Proov 회원 IDX를 넣어 이후 요청에서 우리 회원을 식별한다.
        val claims = JwtClaimsSet.builder()
            .issuer(properties.issuer)
            .subject(userId)
            .claim(SESSION_ID, sessionId)
            .claim("token_type", "access")
            .issuedAt(issuedAt)
            .expiresAt(expiresAt)
            .build()

        // 외부 ID 토큰을 그대로 돌려주지 않고 Proov의 비밀키로 서명한 별도 JWT를 발급한다.
        val header = JwsHeader.with(MacAlgorithm.HS256).build()
        val accessTokenValue = jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).tokenValue

        return TokenDto.of(accessTokenValue, expiresAt)
    }

    companion object {
        // 발급, 검증과 로그아웃이 동일 세션을 참조하도록 키를 공유한다.
        const val SESSION_ID = "sid"
    }
}
