package proov.domain.auth.token

import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import proov.global.config.OAuthProperties

class SocialTokenCipherTests : StringSpec({
    val properties = OAuthProperties(tokenEncryptionKey = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=")
    val cipher = SocialTokenCipher(properties)

    "같은 토큰도 매번 다른 암호문이며 원문을 복구할 수 있다" {
        val encrypted = cipher.encrypt("apple-refresh", "APPLE:client:user")
        encrypted shouldNotBe "apple-refresh"
        encrypted shouldNotBe cipher.encrypt("apple-refresh", "APPLE:client:user")
        cipher.decrypt(encrypted, "APPLE:client:user") shouldBe "apple-refresh"
    }
    "다른 사용자나 앱의 암호문으로 바꿔 끼울 수 없다" {
        val encrypted = cipher.encrypt("apple-refresh", "APPLE:client:user")
        shouldThrowAny { cipher.decrypt(encrypted, "APPLE:client:other-user") }
        shouldThrowAny { cipher.decrypt(encrypted, "APPLE:other-client:user") }
    }
    "암호문을 변조하면 거절한다" {
        val encrypted = cipher.encrypt("apple-refresh", "APPLE:client:user")
        val position = encrypted.length / 2
        val changed = encrypted.substring(0, position) + (if (encrypted[position] == 'A') "B" else "A") + encrypted.substring(position + 1)
        shouldThrowAny { cipher.decrypt(changed, "APPLE:client:user") }
    }
})
