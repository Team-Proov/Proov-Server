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
import proov.domain.auth.component.AccessTokenSessionValidator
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
    fun jwtDecoder(
        sessionValidator: AccessTokenSessionValidator,
    ): JwtDecoder {
        return NimbusJwtDecoder.withSecretKey(secretKey)
            .macAlgorithm(MacAlgorithm.HS256)
            .build()
            .apply {
                val claimsValidator = DelegatingOAuth2TokenValidator(
                    AccessTokenExpiryValidator(),
                    JwtIssuerValidator(properties.issuer),
                    JwtClaimValidator<String>(JwtClaimNames.SUB) { !it.isNullOrBlank() },
                )
                // 잘못된 토큰은 DB 조회 전에 거절해 저장소 상태와 관계없이 401을 유지한다.
                setJwtValidator { token ->
                    val claimsValidationResult = claimsValidator.validate(token)
                    if (claimsValidationResult.hasErrors()) {
                        claimsValidationResult
                    } else {
                        sessionValidator.validate(token)
                    }
                }
            }
    }
}
