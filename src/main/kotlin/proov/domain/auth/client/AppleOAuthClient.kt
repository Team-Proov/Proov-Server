package proov.domain.auth.client

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.ECDSASigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestOperations
import proov.domain.auth.dto.AppleCredential
import proov.domain.auth.dto.VerifiedSocialAccount
import proov.domain.auth.oidc.SocialTokenVerifier
import proov.domain.auth.token.SocialTokenCipher
import proov.domain.user.enums.SocialProvider
import proov.global.config.OAuthProperties
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyFactory
import java.security.interfaces.ECPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Clock
import java.time.Duration
import java.util.Base64
import java.util.Date

class AppleOAuthClient(
    private val properties: OAuthProperties,
    private val restOperations: RestOperations,
    private val verifier: SocialTokenVerifier,
    private val tokenCipher: SocialTokenCipher,
    private val clock: Clock,
    private val jsonMapper: JsonMapper,
) {
    // 활성화된 Apple의 키 오류는 최초 사용자 요청이 아니라 시작 시 발견한다.
    private val privateKey: ECPrivateKey? = properties.apple.privateKeyPath.takeIf { it.isNotBlank() }?.let { path ->
        val encodedKey = Files.readString(Path.of(path))
            .replace("-----BEGIN PRIVATE KEY-----", "").replace("-----END PRIVATE KEY-----", "")
            .replace(
                Regex("\\s"),
                "",
            )
        KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(encodedKey))) as ECPrivateKey
    }

    fun exchange(
        authorizationCode: String,
        identity: VerifiedSocialAccount,
    ): AppleCredential {
        val form = form(identity.clientId)
        form.add("grant_type", "authorization_code")
        form.add("code", authorizationCode)
        val response = try {
            restOperations.postForObject(
                TOKEN_ENDPOINT,
                HttpEntity(
                    form,
                    headers(),
                ),
                JsonNode::class.java,
            )
        } catch (exception: HttpClientErrorException) {
            // 제공자 응답 본문에는 자격증명이 포함될 수 있으므로 원문 예외를 보관하지 않는다.
            val providerError = try {
                jsonMapper.readTree(exception.responseBodyAsByteArray)?.path("error")?.stringValue("")
            } catch (_: JacksonException) {
                null
            }
            if (exception.statusCode.value() == 400 && providerError == "invalid_grant") {
                throw CustomException(ErrorCode.INVALID_ID_TOKEN)
            }
            throw CustomException(ErrorCode.SOCIAL_LOGIN_UNAVAILABLE)
        } catch (exception: RestClientException) {
            throw CustomException(ErrorCode.SOCIAL_LOGIN_UNAVAILABLE)
        } ?: throw CustomException(ErrorCode.SOCIAL_LOGIN_UNAVAILABLE)
        // 두 필드 모두 Apple이 발급한 문자열이어야 가입과 이후 연결 해제를 진행할 수 있다.
        val idToken = response.path("id_token").stringValue("")
        val refreshToken = response.path("refresh_token").stringValue("")
        if (idToken.isBlank() || refreshToken.isBlank()) {
            throw CustomException(ErrorCode.SOCIAL_LOGIN_UNAVAILABLE)
        }
        val returnedIdentity = verifier.verifyCodeExchangeToken(SocialProvider.APPLE, idToken)
        // 임의 코드와 다른 사용자의 ID 토큰을 섞어 저장할 수 없도록 교환 결과도 대조한다.
        if (returnedIdentity.provider != identity.provider || returnedIdentity.socialId != identity.socialId || returnedIdentity.clientId != identity.clientId) {
            throw CustomException(ErrorCode.INVALID_ID_TOKEN)
        }

        return AppleCredential(
            identity.clientId,
            tokenCipher.encrypt(
                refreshToken,
                binding(identity.socialId, identity.clientId),
            ),
        )
    }

    fun revoke(
        socialId: String,
        credential: AppleCredential,
    ) {
        val form = form(credential.clientId)
        form.add(
            "token",
            tokenCipher.decrypt(
                credential.encryptedRefreshToken,
                binding(socialId, credential.clientId),
            ),
        )
        form.add("token_type_hint", "refresh_token")
        try {
            restOperations.postForEntity(
                REVOKE_ENDPOINT,
                HttpEntity(
                    form,
                    headers(),
                ),
                Void::class.java,
            )
        } catch (exception: RestClientException) {
            throw CustomException(ErrorCode.SOCIAL_LOGIN_UNAVAILABLE)
        }
    }

    private fun form(
        clientId: String,
    ): LinkedMultiValueMap<String, String> {
        if (clientId !in properties.apple.clientIds) {
            throw CustomException(ErrorCode.SOCIAL_LOGIN_UNAVAILABLE)
        }

        return LinkedMultiValueMap<String, String>().apply {
            add("client_id", clientId)
            add(
                "client_secret",
                clientSecret(clientId),
            )
        }
    }

    private fun clientSecret(
        clientId: String,
    ): String {
        val now = clock.instant()
        val claims = JWTClaimsSet.Builder().issuer(properties.apple.teamId).subject(clientId)
            .audience("https://appleid.apple.com").issueTime(Date.from(now))
            .expirationTime(Date.from(now.plus(Duration.ofMinutes(5)))).build()

        return SignedJWT(
            JWSHeader.Builder(JWSAlgorithm.ES256).keyID(properties.apple.keyId).build(),
            claims,
        ).apply {
            sign(ECDSASigner(requireNotNull(privateKey) { "Apple 서명키가 설정되지 않았습니다." }))
        }.serialize()
    }

    private fun headers(): HttpHeaders {
        return HttpHeaders().apply { contentType = MediaType.APPLICATION_FORM_URLENCODED }
    }

    private fun binding(
        socialId: String,
        clientId: String,
    ): String {
        return "APPLE:$clientId:$socialId"
    }

    companion object {
        const val TOKEN_ENDPOINT = "https://appleid.apple.com/auth/token"
        const val REVOKE_ENDPOINT = "https://appleid.apple.com/auth/revoke"
    }
}
