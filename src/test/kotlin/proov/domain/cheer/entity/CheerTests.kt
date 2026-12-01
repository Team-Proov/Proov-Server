package proov.domain.cheer.entity

import io.hypersistence.tsid.TSID
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import proov.domain.cheer.enums.CheerType

class CheerTests : StringSpec({
    "공약 응원은 인증 참조 없이 저장한다" {
        val userId = TSID.Factory.getTsid().toString()
        val pledgeId = TSID.Factory.getTsid().toString()
        val cheer = Cheer.forPledge(userId, pledgeId, CheerType.GREAT_JOB)
        cheer.senderUserId shouldBe userId
        cheer.pledgeId shouldBe pledgeId
        cheer.verificationId shouldBe null
        cheer.type shouldBe CheerType.GREAT_JOB
    }
    "화면의 네 가지 응원 문구를 제공한다" {
        CheerType.entries.map { it.label } shouldBe listOf("대단해", "축하해", "조금만 더", "파이팅")
    }
    "유효하지 않은 보낸 회원과 공약 참조를 거절한다" {
        val validId = TSID.Factory.getTsid().toString()
        shouldThrow<IllegalArgumentException> { Cheer.forPledge("bad", validId, CheerType.CHEER_UP) }
        shouldThrow<IllegalArgumentException> { Cheer.forPledge(validId, "bad", CheerType.CHEER_UP) }
    }
})
