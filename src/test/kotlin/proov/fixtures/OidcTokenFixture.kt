package proov.fixtures

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import proov.domain.user.enums.SocialProvider
import java.time.Instant
import java.util.Date
import java.util.UUID

class OidcTokenFixture {
    private val signingKey = RSAKeyGenerator(2048).keyID(UUID.randomUUID().toString()).generate()

    val publicKeys: String = JWKSet(signingKey.toPublicJWK()).toString()

    fun idToken(
        provider: SocialProvider = SocialProvider.KAKAO,
        socialId: String = "social-user",
        key: RSAKey = signingKey,
        algorithm: JWSAlgorithm = JWSAlgorithm.RS256,
        customize: JWTClaimsSet.Builder.() -> Unit = {},
    ): String {
        // 운영 메타데이터의 오타를 테스트도 그대로 따르지 않도록 기대 발급자를 독립적으로 정한다.
        val issuer = when (provider) {
            SocialProvider.APPLE -> "https://appleid.apple.com"
            SocialProvider.KAKAO -> "https://kauth.kakao.com"
            SocialProvider.GOOGLE -> "https://accounts.google.com"
        }
        val now = Instant.now()
        val claims = JWTClaimsSet.Builder()
            .issuer(issuer)
            .audience("integration-client")
            .subject(socialId)
            .issueTime(Date.from(now.minusSeconds(60)))
            .expirationTime(Date.from(now.plusSeconds(3600)))
            .apply(customize)
            .build()

        return SignedJWT(
            JWSHeader.Builder(algorithm).keyID(key.keyID).build(),
            claims,
        )
            .apply { sign(RSASSASigner(key)) }
            .serialize()
    }

    fun invalidSignatureToken(): String {
        val otherKey = RSAKeyGenerator(2048).keyID(signingKey.keyID).generate()

        return idToken(key = otherKey)
    }

    fun unknownKeyToken(): String {
        val otherKey = RSAKeyGenerator(2048).keyID(UUID.randomUUID().toString()).generate()

        return idToken(key = otherKey)
    }
}
