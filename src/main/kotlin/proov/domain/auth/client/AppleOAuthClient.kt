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
import org.springframework.util.MultiValueMap
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestOperations
import proov.domain.auth.component.SocialTokenCipher
import proov.domain.auth.dto.AppleCredential
import proov.domain.auth.dto.VerifiedSocialAccount
import proov.domain.auth.oidc.SocialTokenVerifier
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

// Apple의 인가 코드 교환과 토큰 폐기 API를 호출한다. Apple은 저장해 둔 재발급 토큰이 있어야 연결 해제를 받아 주므로
// 로그인과 가입 때 코드를 교환해 재발급 토큰을 받아 두고, 회원탈퇴 때 그 토큰의 폐기를 요청한다.
// 외부 호출이므로 호출하는 쪽이 DB 트랜잭션 밖에서 실행한다.
class AppleOAuthClient(
    private val properties: OAuthProperties,
    private val restOperations: RestOperations,
    private val socialTokenVerifier: SocialTokenVerifier,
    private val socialTokenCipher: SocialTokenCipher,
    private val clock: Clock,
    private val jsonMapper: JsonMapper,
) {
    // Apple 로그인을 켠 환경에서는 키의 오류를 첫 로그인 요청이 아니라 서버를 시작할 때 발견한다.
    private val privateKey: ECPrivateKey? = loadPrivateKey()

    // Apple 로그인과 가입에서만 인가 코드를 교환한다. 다른 제공자는 서버가 보관할 재발급 토큰이 없다.
    fun exchangeIfApple(
        provider: SocialProvider,
        authorizationCode: String?,
        verifiedSocialAccount: VerifiedSocialAccount,
    ): AppleCredential? {
        if (provider != SocialProvider.APPLE) {
            return null
        }

        // 요청 DTO가 Apple의 인가 코드를 필수로 확인한다. 다른 경로로 만든 커맨드에도 같은 조건을 지킨다.
        val appleAuthorizationCode = authorizationCode?.takeIf { it.isNotBlank() }
            ?: throw CustomException(ErrorCode.INVALID_INPUT)

        return exchange(appleAuthorizationCode, verifiedSocialAccount)
    }

    fun exchange(
        authorizationCode: String,
        identity: VerifiedSocialAccount,
    ): AppleCredential {
        val form = createForm(identity.clientId)
        form.add("grant_type", "authorization_code")
        form.add("code", authorizationCode)
        val request = createRequest(form)

        val response = try {
            restOperations.postForObject(
                TOKEN_ENDPOINT,
                request,
                JsonNode::class.java,
            )
        } catch (exception: HttpClientErrorException) {
            // 이미 쓴 코드이거나 다른 앱의 코드이면 Apple이 invalid_grant로 답한다. 앱이 소셜 로그인을 다시 하도록 401로 구분한다.
            if (isInvalidGrant(exception)) {
                throw CustomException(ErrorCode.INVALID_ID_TOKEN)
            }

            // 우리 client secret이나 설정이 잘못된 경우다. 사용자 입력 문제가 아니므로 503으로 응답한다.
            throw CustomException(
                ErrorCode.SOCIAL_LOGIN_UNAVAILABLE,
                cause = exception,
            )
        } catch (exception: RestClientException) {
            throw CustomException(
                ErrorCode.SOCIAL_LOGIN_UNAVAILABLE,
                cause = exception,
            )
        } ?: throw CustomException(ErrorCode.SOCIAL_LOGIN_UNAVAILABLE)

        // 두 값이 모두 문자열로 와야 계정 대조와 이후 연결 해제를 할 수 있다.
        val exchangedIdToken = response.path("id_token").stringValue("")
        val refreshToken = response.path("refresh_token").stringValue("")
        if (exchangedIdToken.isBlank() || refreshToken.isBlank()) {
            throw CustomException(ErrorCode.SOCIAL_LOGIN_UNAVAILABLE)
        }

        // 코드 교환으로 받은 ID 토큰이 앱이 보낸 ID 토큰과 같은 계정, 같은 앱의 것인지 대조한다.
        // 다른 계정의 인가 코드를 섞어 보내 남의 재발급 토큰을 자기 회원에 저장하는 것을 막는다.
        val exchangedIdentity = socialTokenVerifier.verifyCodeExchangeToken(SocialProvider.APPLE, exchangedIdToken)
        if (exchangedIdentity.socialId != identity.socialId || exchangedIdentity.clientId != identity.clientId) {
            throw CustomException(ErrorCode.INVALID_ID_TOKEN)
        }

        val accountBinding = createAccountBinding(identity.socialId, identity.clientId)
        val encryptedRefreshToken = socialTokenCipher.encrypt(refreshToken, accountBinding)

        return AppleCredential.of(identity.clientId, encryptedRefreshToken)
    }

    fun revoke(
        socialId: String,
        appleCredential: AppleCredential,
    ) {
        val accountBinding = createAccountBinding(socialId, appleCredential.clientId)
        val refreshToken = socialTokenCipher.decrypt(appleCredential.encryptedRefreshToken, accountBinding)
        val form = createForm(appleCredential.clientId)
        form.add("token", refreshToken)
        form.add("token_type_hint", "refresh_token")
        val request = createRequest(form)

        // Apple은 이미 폐기한 토큰에도 200으로 답하므로, 응답을 놓쳐 다시 요청해도 같은 결과가 된다.
        try {
            restOperations.postForEntity(
                REVOKE_ENDPOINT,
                request,
                Void::class.java,
            )
        } catch (exception: RestClientException) {
            throw CustomException(
                ErrorCode.SOCIAL_LOGIN_UNAVAILABLE,
                cause = exception,
            )
        }
    }

    private fun createForm(
        clientId: String,
    ): LinkedMultiValueMap<String, String> {
        // 지금 설정에 없는 Client ID로는 요청을 서명하지 않는다. 설정에서 뺀 앱으로 발급한 토큰이 남아 있는 경우다.
        if (clientId !in properties.apple.clientIds) {
            throw CustomException(ErrorCode.SOCIAL_LOGIN_UNAVAILABLE)
        }

        val clientSecret = createClientSecret(clientId)
        val form = LinkedMultiValueMap<String, String>()
        form.add("client_id", clientId)
        form.add("client_secret", clientSecret)

        return form
    }

    private fun createRequest(
        form: MultiValueMap<String, String>,
    ): HttpEntity<MultiValueMap<String, String>> {
        val headers = HttpHeaders()
        headers.contentType = MediaType.APPLICATION_FORM_URLENCODED

        return HttpEntity(form, headers)
    }

    // Apple은 고정 비밀값 대신 Team ID와 Key ID, .p8 키로 서명한 짧은 수명의 JWT를 client secret으로 받는다.
    private fun createClientSecret(
        clientId: String,
    ): String {
        val issuedAt = clock.instant()
        val expiresAt = issuedAt.plus(CLIENT_SECRET_TTL)
        val claims = JWTClaimsSet.Builder()
            .issuer(properties.apple.teamId)
            .subject(clientId)
            .audience(APPLE_AUDIENCE)
            .issueTime(Date.from(issuedAt))
            .expirationTime(Date.from(expiresAt))
            .build()
        val header = JWSHeader.Builder(JWSAlgorithm.ES256).keyID(properties.apple.keyId).build()
        val signingKey = requireNotNull(privateKey) { "Apple 서명 키가 설정되지 않았습니다." }
        val clientSecret = SignedJWT(header, claims)
        clientSecret.sign(ECDSASigner(signingKey))

        return clientSecret.serialize()
    }

    private fun isInvalidGrant(
        exception: HttpClientErrorException,
    ): Boolean {
        // error_description 같은 다른 필드에 같은 문자열이 있어도 속지 않도록 error 필드만 읽는다.
        val providerError = try {
            jsonMapper.readTree(exception.responseBodyAsByteArray).path("error").stringValue("")
        } catch (_: JacksonException) {
            ""
        }

        return exception.statusCode.value() == 400 && providerError == "invalid_grant"
    }

    // 설정 검증이 키 내용과 파일 경로 중 하나만 허용한다. 둘 다 없으면 Apple 로그인을 켜지 않은 환경이다.
    private fun loadPrivateKey(): ECPrivateKey? {
        val apple = properties.apple
        val pem = when {
            // 키 파일을 함께 배포할 수 없는 Lambda는 .p8 파일의 PEM 내용을 설정값으로 받는다.
            apple.privateKey.isNotBlank() -> apple.privateKey
            apple.privateKeyPath.isNotBlank() -> Files.readString(Path.of(apple.privateKeyPath))
            else -> return null
        }
        val encodedKey = pem
            .replace("-----BEGIN PRIVATE KEY-----", "")
            .replace("-----END PRIVATE KEY-----", "")
            .replace(WHITESPACE, "")
        val keySpec = PKCS8EncodedKeySpec(Base64.getDecoder().decode(encodedKey))

        return KeyFactory.getInstance("EC").generatePrivate(keySpec) as ECPrivateKey
    }

    // 재발급 토큰을 암호화할 때 묶는 소셜 계정이다. 저장할 때와 폐기할 때 같은 값이어야 복호화된다.
    private fun createAccountBinding(
        socialId: String,
        clientId: String,
    ): String {
        return "APPLE:$clientId:$socialId"
    }

    companion object {
        const val TOKEN_ENDPOINT = "https://appleid.apple.com/auth/token"
        const val REVOKE_ENDPOINT = "https://appleid.apple.com/auth/revoke"
        private const val APPLE_AUDIENCE = "https://appleid.apple.com"
        private val CLIENT_SECRET_TTL = Duration.ofMinutes(5)
        private val WHITESPACE = Regex("\\s")
    }
}
