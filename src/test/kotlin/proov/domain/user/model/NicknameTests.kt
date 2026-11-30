package proov.domain.user.model

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

class NicknameTests : StringSpec({
    "앞뒤와 연속 공백을 정리한다" {
        Nickname.of("  꾸준한   수달  ").value shouldBe "꾸준한 수달"
    }
    "1자와 15자를 허용한다" {
        Nickname.of("가").value shouldBe "가"
        Nickname.of("가".repeat(15)).value shouldBe "가".repeat(15)
    }
    "빈 값과 16자는 거절한다" {
        shouldThrow<CustomException> { Nickname.of(" ") }.errorCode shouldBe ErrorCode.NICKNAME_LENGTH
        shouldThrow<CustomException> { Nickname.of("가".repeat(16)) }.errorCode shouldBe ErrorCode.NICKNAME_LENGTH
    }
    "화면의 한 글자인 조합형 한글과 이모지를 지원한다" {
        Nickname.of("가").value shouldBe "가"
        Nickname.of("🧑🏽‍💻".repeat(15)).value shouldBe "🧑🏽‍💻".repeat(15)
    }
    "대소문자와 전각 차이는 같은 중복 비교 키를 만든다" {
        Nickname.of("ＦＯＯ").comparisonKey shouldBe Nickname.of("foo").comparisonKey
    }
    "운영자 사칭과 공백을 끼운 사칭도 거절한다" {
        for (nickname in listOf("ＡＤＭＩＮ", "a d m i n", "a\u200Ddmin", "프루부 운영자")) {
            shouldThrow<CustomException> { Nickname.of(nickname) }.errorCode shouldBe ErrorCode.NICKNAME_BLOCKED
        }
    }
    "일반 특수문자와 내부 공백을 허용한다" {
        Nickname.of("수달 ! 23").value shouldBe "수달 ! 23"
    }
    "방향 제어 문자와 보이지 않는 문자를 거절한다" {
        shouldThrow<CustomException> { Nickname.of("수달\u200B") }.errorCode shouldBe ErrorCode.NICKNAME_INVALID_CHAR
    }
    "보이지 않는 문자나 결합 문자만으로 닉네임을 만들 수 없다" {
        for (nickname in listOf("\u200D", "\uFE0F", "\u00AD", "\u0301", "\u200D \uFE0F", "\u3164", "\u2800")) {
            shouldThrow<CustomException> { Nickname.of(nickname) }.errorCode shouldBe ErrorCode.NICKNAME_INVALID_CHAR
        }
    }
})
