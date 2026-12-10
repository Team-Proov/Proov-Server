package proov.domain.auth.component

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.HexFormat

// 인증에 사용하는 Refresh Token·로그인 시도 토큰·nonce의 난수와 비교용 해시를 만든다. Access JWT 발급은 담당하지 않는다.
object RandomTokenGenerator {
    // 토큰 값을 추측하기 어렵도록 일반 Random 대신 암호학적 난수 생성기를 사용한다.
    private val secureRandom = SecureRandom()

    // 32바이트 난수(256비트)를 URL에서 쓸 수 있는 43자 문자열로 인코딩한다. JWT 발급이나 암호화는 하지 않는다.
    fun generate(): String {
        val randomBytes = ByteArray(32)
        secureRandom.nextBytes(randomBytes)

        val encoder = Base64.getUrlEncoder().withoutPadding()

        return encoder.encodeToString(randomBytes)
    }

    // 토큰을 SHA-256으로 해시해 64자리 16진수로 반환한다. DB에는 이 값만 저장하고 같은 토큰인지 비교한다.
    fun hash(
        token: String,
    ): String {
        val tokenBytes = token.toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256")
        val hashBytes = digest.digest(tokenBytes)

        return HexFormat.of().formatHex(hashBytes)
    }
}
