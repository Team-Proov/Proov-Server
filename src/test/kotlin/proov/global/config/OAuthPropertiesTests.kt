package proov.global.config

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import jakarta.validation.Validation

class OAuthPropertiesTests : StringSpec({
    val factory = Validation.buildDefaultValidatorFactory()
    afterSpec { factory.close() }

    "비활성 제공자는 키 없이도 실행할 수 있다" {
        factory.validator.validate(OAuthProperties()).isEmpty() shouldBe true
    }
    "Apple을 켜면 서명키와 암호화 키 누락을 시작 시 거절한다" {
        val violations = factory.validator.validate(OAuthProperties(apple = OAuthProperties.Apple(listOf("apple-app"))))
        violations.map { it.propertyPath.toString() }.toSet().containsAll(setOf("appleConfigured", "tokenEncryptionKeyValid")) shouldBe true
    }
    "Kakao를 켜면 서버 Admin Key가 필요하다" {
        factory.validator.validate(OAuthProperties(kakao = OAuthProperties.Kakao(listOf("kakao-app")))).isEmpty() shouldBe false
        factory.validator.validate(OAuthProperties(kakao = OAuthProperties.Kakao(listOf("kakao-app"), "admin-key"))).isEmpty() shouldBe true
    }
    "설정 객체 문자열은 비밀키를 출력하지 않는다" {
        OAuthProperties(tokenEncryptionKey = "do-not-log").toString().contains("do-not-log") shouldBe false
        OAuthProperties.Kakao(adminKey = "do-not-log").toString().contains("do-not-log") shouldBe false
    }
})
