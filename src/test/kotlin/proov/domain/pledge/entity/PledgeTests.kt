package proov.domain.pledge.entity

import io.hypersistence.tsid.TSID
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.time.Instant

class PledgeTests : StringSpec({
    val memberId = TSID.Factory.getTsid().toString()
    val startsAt = Instant.parse("2026-12-01T15:00:00Z")
    val endsAt = Instant.parse("2026-12-29T15:00:00Z")

    "주간 목표 일수와 하루 인증 횟수로 세 가지 주기를 표현한다" {
        for ((days, count) in listOf(7 to 2, 3 to 1, 4 to 2)) {
            val pledge = Pledge.create(memberId, "공약", days, count, startsAt, endsAt)
            pledge.weeklyTargetDays shouldBe days
            pledge.dailyTargetCount shouldBe count
            pledge.startsAt shouldBe startsAt
            pledge.endsAt shouldBe endsAt
        }
    }
    "잘못된 주기와 역전된 기간을 거절한다" {
        for (days in listOf(0, 8)) {
            shouldThrow<IllegalArgumentException> { Pledge.create(memberId, "공약", days, 1, startsAt, endsAt) }
        }
        shouldThrow<IllegalArgumentException> { Pledge.create(memberId, "공약", 7, 0, startsAt, endsAt) }
        shouldThrow<IllegalArgumentException> { Pledge.create(memberId, "공약", 7, 1, endsAt, startsAt) }
        shouldThrow<IllegalArgumentException> { Pledge.create(memberId, "공약", 7, 1, startsAt, startsAt) }
    }
    "공약 수정은 세 번까지만 가능하다" {
        val pledge = Pledge.create(memberId, "첫 공약", 7, 1, startsAt, endsAt)
        repeat(3) { pledge.revise(memberId, "수정한 공약", 3, 2, startsAt, endsAt) }
        pledge.revisionCount shouldBe 3
        shouldThrow<IllegalStateException> { pledge.revise(memberId, "네 번째 수정", 3, 2, startsAt, endsAt) }
        pledge.revisionCount shouldBe 3
    }
    "수정 검증에 실패하면 횟수와 이전 값을 유지한다" {
        val pledge = Pledge.create(memberId, "원래 공약", 7, 1, startsAt, endsAt)
        shouldThrow<IllegalArgumentException> { pledge.revise(memberId, "바뀐 공약", 0, 2, startsAt, endsAt) }
        pledge.title shouldBe "원래 공약"
        pledge.weeklyTargetDays shouldBe 7
        pledge.revisionCount shouldBe 0
    }
})
