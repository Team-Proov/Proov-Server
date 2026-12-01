package proov.domain.room.entity

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.hypersistence.tsid.TSID
import proov.domain.room.enums.RoomMemberRole
import java.time.Instant

class RoomTests : StringSpec({
    "모임 이름과 초대 코드는 정규화하고 정원 기본값은 한 명이다" {
        val room = Room.create("  함께 실천  ", " proov123 ")
        room.name shouldBe "함께 실천"
        room.inviteCode shouldBe "PROOV123"
        room.capacity shouldBe 1
    }
    "모임 정원은 한 명 이상 열 명까지다" {
        for (capacity in listOf(0, 11)) {
            shouldThrow<IllegalArgumentException> { Room.create("모임", "CODE", capacity) }
        }
    }
    "모임 제목은 화면 글자 기준으로 검증한다" {
        Room.create("가".repeat(15), "CODE").name shouldBe "가".repeat(15)
        Room.create("😀".repeat(15), "CODE").name shouldBe "😀".repeat(15)
        shouldThrow<IllegalArgumentException> { Room.create("가".repeat(16), "CODE") }
        shouldThrow<IllegalArgumentException> { Room.create(" ", "CODE") }
        shouldThrow<IllegalArgumentException> { Room.create("잘못된\n제목", "CODE") }
        shouldThrow<IllegalArgumentException> { Room.create("\u200B", "CODE") }
        shouldThrow<IllegalArgumentException> { Room.create("\u0301", "CODE") }
        shouldThrow<IllegalArgumentException> { Room.create("\u3164", "CODE") }
        shouldThrow<IllegalArgumentException> { Room.create("이름\uE000", "CODE") }
        Room.create("함께 👩‍💻", "CODE").name shouldBe "함께 👩‍💻"
    }
    "초대 코드가 비어 있으면 모임을 만들지 않는다" {
        shouldThrow<IllegalArgumentException> { Room.create("모임", " ") }
    }
    "중복 종료로 처음 종료한 시각을 바꾸지 않는다" {
        val room = Room.create("모임", "CODE")
        val firstEndedAt = Instant.parse("2026-12-01T10:00:00Z")
        room.end(firstEndedAt)
        room.end(firstEndedAt.plusSeconds(60))
        room.endedAt shouldBe firstEndedAt
    }
    "참여 관계의 식별자는 TSID 표기로 통일한다" {
        val roomId = TSID.Factory.getTsid().toString()
        val userId = TSID.Factory.getTsid().toString()
        val member = RoomMember.create(roomId.lowercase(), userId, RoomMemberRole.OWNER)
        member.roomId shouldBe roomId
        member.userId shouldBe userId
        member.role shouldBe RoomMemberRole.OWNER
        shouldThrow<IllegalArgumentException> { RoomMember.create("bad", userId) }
    }
})
