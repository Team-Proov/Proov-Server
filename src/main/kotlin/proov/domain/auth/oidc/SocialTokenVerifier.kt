package proov.domain.auth.oidc

import org.slf4j.LoggerFactory
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator
import org.springframework.security.oauth2.jwt.BadJwtException
import org.springframework.security.oauth2.jwt.JwtClaimNames
import org.springframework.security.oauth2.jwt.JwtClaimValidator
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtException
import org.springframework.security.oauth2.jwt.JwtTimestampValidator
import org.springframework.security.oauth2.jwt.MappedJwtClaimSetConverter
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.web.client.RestOperations
import proov.domain.user.enums.SocialProvider
import proov.domain.auth.dto.VerifiedSocialIdentity
import proov.global.config.OAuthProperties
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Instant

/**
 * 외부 ID 토큰을 신뢰하기 전에 서명과 필수 클레임을 검증해 계정 위조를 막는다.
 */
class SocialTokenVerifier(
    properties: OAuthProperties,
    restOperations: RestOperations,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val allowedClientIds = OidcProvider.entries.associate { it.socialProvider to it.clientIds(properties) }

    private val decoders: Map<SocialProvider, JwtDecoder> =
        OidcProvider.entries.associate { it.socialProvider to decoder(it, it.clientIds(properties), restOperations) }

    fun verify(
        provider: SocialProvider,
        idToken: String,
        expectedNonce: String,
    ): VerifiedSocialIdentity {
        // 토큰 오류와 제공자 장애를 구분해 앱이 재로그인·재시도를 결정하게 한다.
        val jwt = try {
            decoders.getValue(provider).decode(idToken)
        } catch (e: BadJwtException) {
            throw CustomException(ErrorCode.INVALID_ID_TOKEN, "${provider.name} ${e.message}", e)
        } catch (e: JwtException) {
            throw CustomException(ErrorCode.SOCIAL_LOGIN_UNAVAILABLE, "${provider.name} ${e.message}", e)
        }
        // 이메일 대신 제공자가 보장하는 계정 식별자로 회원을 찾는다.
        val socialId = jwt.subject?.takeIf { it.isNotBlank() }
            ?: throw CustomException(ErrorCode.INVALID_ID_TOKEN, "${provider.name} sub 없음")
        if (jwt.claims["nonce"] != expectedNonce) throw CustomException(ErrorCode.INVALID_ID_TOKEN)
        val clientId = jwt.audience.orEmpty().singleOrNull()?.takeIf { it in allowedClientIds.getValue(provider) }
            ?: throw CustomException(ErrorCode.INVALID_ID_TOKEN)
        return VerifiedSocialIdentity(provider, socialId, clientId)
    }

    private fun decoder(
        provider: OidcProvider,
        clientIds: List<String>,
        restOperations: RestOperations,
    ): JwtDecoder {
        if (clientIds.isEmpty()) {
            log.warn("{} client ID가 설정되지 않아 이 제공자의 ID 토큰은 모두 거절합니다.", provider.name)
        }
        val claimConverter = MappedJwtClaimSetConverter.withDefaults(emptyMap())
        return NimbusJwtDecoder.withJwkSetUri(provider.jwkSetUri)
            .restOperations(restOperations)
            .build()
            .apply {
                setClaimSetConverter { claims ->
                    claimConverter.convert(claims).apply {
                        // Spring Security가 누락된 iat를 exp - 1초로 채우므로 원본 클레임을 확인한다.
                        if (JwtClaimNames.IAT !in claims) remove(JwtClaimNames.IAT)
                    }
                }
                setJwtValidator(
                    DelegatingOAuth2TokenValidator(
                        JwtTimestampValidator().apply { setAllowEmptyExpiryClaim(false) },
                        JwtClaimValidator<Instant>(JwtClaimNames.IAT) { true },
                        JwtClaimValidator<String>(JwtClaimNames.ISS) { it in provider.issuers },
                        JwtClaimValidator<List<String>>(JwtClaimNames.AUD) { audiences -> audiences.any { it in clientIds } },
                    ),
                )
            }
    }
}
