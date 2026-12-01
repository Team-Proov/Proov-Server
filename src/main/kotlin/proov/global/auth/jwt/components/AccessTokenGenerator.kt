package proov.global.auth.jwt.components

import org.springframework.security.oauth2.jose.jws.MacAlgorithm
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.stereotype.Component
import proov.global.auth.jwt.config.JwtProperties
import proov.global.auth.jwt.dto.TokenDto
import java.time.Instant
import java.time.Clock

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
        val issuedAt = clock.instant()
        val expiresAt = issuedAt.plus(properties.accessTokenTtl)
        val claims = JwtClaimsSet.builder()
            .issuer(properties.issuer)
            .subject(userId)
            .claim(SESSION_ID, sessionId)
            .claim("token_type", "access")
            .issuedAt(issuedAt)
            .expiresAt(expiresAt)
            .build()
        val header = JwsHeader.with(MacAlgorithm.HS256).build()
        val accessTokenValue = jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).tokenValue
        return TokenDto.of(accessTokenValue, expiresAt)
    }

    companion object {
        // 발급·검증·로그아웃이 동일 세션을 참조하도록 키를 공유한다.
        const val SESSION_ID = "sid"
    }
}
