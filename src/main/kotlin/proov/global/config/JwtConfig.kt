package proov.global.config

import com.nimbusds.jose.jwk.source.ImmutableSecret
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator
import org.springframework.security.oauth2.jose.jws.MacAlgorithm
import org.springframework.security.oauth2.jwt.JwtClaimNames
import org.springframework.security.oauth2.jwt.JwtClaimValidator
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.JwtIssuerValidator
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder
import proov.global.auth.jwt.components.AccessTokenExpiryValidator
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

// Proov Access JWT의 서명과 검증을 연결한다. 외부 제공자의 ID 토큰 검증기는 별도로 구성한다.
@Configuration
@EnableConfigurationProperties(JwtProperties::class)
class JwtConfig(
    private val properties: JwtProperties,
) {
    private val secretKey: SecretKey = SecretKeySpec(
        properties.secret.toByteArray(),
        "HmacSHA256",
    )

    @Bean
    fun jwtEncoder(): JwtEncoder {
        return NimbusJwtEncoder(ImmutableSecret(secretKey))
    }

    @Bean
    fun jwtDecoder(): JwtDecoder {
        return NimbusJwtDecoder.withSecretKey(secretKey)
            .macAlgorithm(MacAlgorithm.HS256)
            .build()
            .apply {
                // 서명 검증 후 시간과 iss를 확인한다. 시간 검증만 별도로 조합해 만료 오류 코드를 구분한다.
                setJwtValidator(
                    DelegatingOAuth2TokenValidator(
                        AccessTokenExpiryValidator(),
                        JwtIssuerValidator(properties.issuer),
                        // 컨트롤러에 도달하기 전에 회원 IDX가 없는 토큰을 401로 거절한다.
                        JwtClaimValidator<String>(JwtClaimNames.SUB) { it.isNotBlank() },
                    ),
                )
            }
    }
}
