package proov.domain.auth.oidc

import org.slf4j.LoggerFactory
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator
import org.springframework.security.oauth2.jwt.BadJwtException
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtClaimNames
import org.springframework.security.oauth2.jwt.JwtClaimValidator
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtException
import org.springframework.security.oauth2.jwt.JwtTimestampValidator
import org.springframework.security.oauth2.jwt.MappedJwtClaimSetConverter
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.web.client.RestOperations
import proov.domain.user.enums.SocialProvider
import proov.domain.auth.component.RandomTokenGenerator
import proov.domain.auth.dto.VerifiedSocialAccount
import proov.global.config.OAuthProperties
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.security.MessageDigest
import java.time.Instant

// 소셜 로그인에서만 쓰는 제공자별 검증기다. 공통 API 인증과 달리 외부 ID 토큰에서 계정 식별자를 얻는다.
// 공개키 조회와 서명 검증은 Nimbus에 맡기고, 제공자별 검증 기준과 오류 분류를 담당한다.
class SocialTokenVerifier(
    properties: OAuthProperties,
    restOperations: RestOperations,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private val decoders: Map<SocialProvider, JwtDecoder> = OidcProvider.entries.associate { provider ->
        provider.socialProvider to createDecoder(provider, provider.clientIds(properties), restOperations)
    }

    fun verify(
        provider: SocialProvider,
        idToken: String,
        expectedNonceHash: String,
    ): VerifiedSocialAccount {
        val jwt = decode(provider, idToken)

        // 앱이 본문에 적은 값이 아니라 서명 검증을 마친 ID 토큰의 nonce를 로그인 시도에 저장한 해시와 비교한다.
        // 다른 로그인 요청에서 발급받았거나 예전에 받아 둔 ID 토큰은 nonce가 없거나 달라 여기서 거절된다.
        val nonce = jwt.claims["nonce"] as? String ?: throw CustomException(ErrorCode.INVALID_ID_TOKEN)
        val isIssuedForLoginAttempt = MessageDigest.isEqual(
            RandomTokenGenerator.hash(nonce).toByteArray(),
            expectedNonceHash.toByteArray(),
        )
        if (!isIssuedForLoginAttempt) {
            throw CustomException(ErrorCode.INVALID_ID_TOKEN)
        }

        return toVerifiedSocialAccount(provider, jwt)
    }

    // Apple 인가 코드를 교환해 서버가 Apple에서 직접 받은 ID 토큰을 검증한다. 로그인 시도의 nonce는 앱이 보낸 ID 토큰에서
    // 이미 대조했으므로 여기서는 서명과 클레임만 확인하고, 두 토큰이 같은 계정인지는 호출한 쪽이 비교한다.
    fun verifyCodeExchangeToken(
        provider: SocialProvider,
        idToken: String,
    ): VerifiedSocialAccount {
        val jwt = decode(provider, idToken)

        return toVerifiedSocialAccount(provider, jwt)
    }

    private fun decode(
        provider: SocialProvider,
        idToken: String,
    ): Jwt {
        // 외부 라이브러리의 실패를 로그인 오류로 번역한다. HTTP 응답 작성은 GlobalExceptionHandler가 맡는다.
        return try {
            decoders.getValue(provider).decode(idToken)
        } catch (exception: BadJwtException) {
            // 형식, 서명과 클레임이 잘못된 토큰은 401로 구분해 새 로그인을 유도한다.
            throw CustomException(
                ErrorCode.INVALID_ID_TOKEN,
                "${provider.name} ${exception.message}",
                exception,
            )
        } catch (exception: JwtException) {
            // 공개키 조회 같은 검증 인프라 실패는 503으로 구분해 정상 토큰을 잘못된 토큰으로 취급하지 않는다.
            throw CustomException(
                ErrorCode.SOCIAL_LOGIN_UNAVAILABLE,
                "${provider.name} ${exception.message}",
                exception,
            )
        }
    }

    private fun toVerifiedSocialAccount(
        provider: SocialProvider,
        jwt: Jwt,
    ): VerifiedSocialAccount {
        // 이메일 대신 제공자가 보장하는 계정 식별자로 회원을 찾는다.
        val socialId = jwt.subject?.takeIf { it.isNotBlank() }
            ?: throw CustomException(
                ErrorCode.INVALID_ID_TOKEN,
                "${provider.name} sub 없음",
            )

        // 디코더의 검증기가 aud를 등록한 Client ID 하나로 확정했다. 그 조건이 바뀌어도 여기서 다시 하나인지 확인한다.
        val clientId = jwt.audience?.singleOrNull() ?: throw CustomException(ErrorCode.INVALID_ID_TOKEN)

        return VerifiedSocialAccount.of(provider, socialId, clientId)
    }

    private fun createDecoder(
        provider: OidcProvider,
        clientIds: List<String>,
        restOperations: RestOperations,
    ): JwtDecoder {
        if (clientIds.isEmpty()) {
            log.warn("{} client ID가 설정되지 않아 이 제공자의 ID 토큰은 모두 거절합니다.", provider.name)
        }

        val claimConverter = MappedJwtClaimSetConverter.withDefaults(emptyMap())

        // 요청의 URL을 사용하지 않고 고정된 제공자 공개키로 서명을 확인한다. 키 캐시와 갱신은 Nimbus가 담당한다.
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

                // 서명이 맞아도 다른 앱용이거나 만료된 토큰이면 거절하도록 필수 클레임을 함께 검증한다.
                setJwtValidator(
                    DelegatingOAuth2TokenValidator(
                        // exp를 필수로 요구하고 exp와 nbf를 허용 시간 오차와 함께 검증한다.
                        JwtTimestampValidator().apply { setAllowEmptyExpiryClaim(false) },

                        // JwtClaimValidator는 null을 거절하므로 이 조건은 원본 iat의 존재를 요구한다.
                        JwtClaimValidator<Instant>(JwtClaimNames.IAT) { true },

                        // 토큰을 보낸 provider와 실제 발급자가 같은지 확인한다.
                        JwtClaimValidator<String>(JwtClaimNames.ISS) { it in provider.issuers },

                        // 검증한 앱 대상을 하나로 확정해야 다른 앱용 토큰이나 모호한 audience를 허용하지 않는다.
                        JwtClaimValidator<List<String>>(JwtClaimNames.AUD) { audiences -> audiences.singleOrNull() in clientIds },
                    ),
                )
            }
    }
}
