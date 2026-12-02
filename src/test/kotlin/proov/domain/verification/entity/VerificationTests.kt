package proov.domain.verification.entity

import io.hypersistence.tsid.TSID
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.time.Instant

class VerificationTests : StringSpec({
    val pledgeId = TSID.Factory.getTsid().toString()
    val verifiedAt = Instant.parse("2026-12-01T10:20:30Z")

    "인증 내용을 정리하고 완료 시각은 UTC Instant로 보존한다" {
        val verification = Verification.create(pledgeId, "  오늘도 정해진 목표를 끝까지 실천했습니다.  ", verifiedAt)
        verification.content shouldBe "오늘도 정해진 목표를 끝까지 실천했습니다."
        verification.verifiedAt shouldBe verifiedAt
    }
    "인증 내용은 유니코드 코드 포인트 기준으로 길이를 검증한다" {
        Verification.create(pledgeId, "😀".repeat(15), verifiedAt).content shouldBe "😀".repeat(15)
        Verification.create(pledgeId, "가".repeat(300), verifiedAt).content.length shouldBe 300
        for (content in listOf("가".repeat(14), "가".repeat(301), " ".repeat(20))) {
            shouldThrow<IllegalArgumentException> { Verification.create(pledgeId, content, verifiedAt) }
        }
    }
    "유효하지 않은 공약 참조를 거절한다" {
        shouldThrow<IllegalArgumentException> { Verification.create("not-an-id", "오늘도 정해진 목표를 끝까지 실천했습니다.", verifiedAt) }
    }
})
