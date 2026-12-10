package proov.domain.user.controller

import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.transaction.support.TransactionTemplate
import proov.common.IntegrationSpec
import proov.config.AdjustableClock
import proov.config.AdjustableClockConfig
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.promise.entity.Promise
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.verification.entity.Verification
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@ApplyExtension(SpringExtension::class)
@Import(AdjustableClockConfig::class)
class MyPageControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val transaction: TransactionTemplate,
    @Autowired private val entities: EntityManager,
    @Autowired private val clock: AdjustableClock,
    @Autowired private val json: JsonMapper,
) : IntegrationSpec() {
    init {
        beforeTest { clock.reset(Instant.parse("2026-12-10T14:59:59Z")) }

        test("회원 현지 날짜의 인증은 공약 수와 횟수에 관계없이 하루만 세고 지난 최고 기록을 유지한다") {
            val member = newMember("회원", ZoneId.of("+09:00"))
            val first = newPromise(member.id, "ABCD2345")
            val second = newPromise(member.id, "WXYZ2345")
            verifyAt(first.id, "2026-11-30T15:10:00Z", "2026-12-01T15:10:00Z", "2026-12-02T15:10:00Z")
            verifyAt(first.id, "2026-12-07T23:00:00Z", "2026-12-08T15:30:00Z")
            verifyAt(second.id, "2026-12-09T01:00:00Z")
            val other = newMember("친구", ZoneId.of("Asia/Seoul"))
            verifyAt(newPromise(other.id, "2345ABCD").id, "2026-12-09T16:00:00Z")
            // 현지 11일의 미래 기록은 현재나 과거 최고 기록을 늘리지 않는다.
            verifyAt(second.id, "2026-12-11T04:00:00Z")

            val profile = summary(member.id)
            profile.path("nickname").asString() shouldBe "회원"
            profile.path("currentStreakDays").asInt() shouldBe 2
            profile.path("longestStreakDays").asInt() shouldBe 3

            clock.reset(Instant.parse("2026-12-10T15:00:00Z"))
            summary(member.id).path("currentStreakDays").asInt() shouldBe 0
            summary(member.id).path("longestStreakDays").asInt() shouldBe 3
        }

        test("인증이 없는 회원과 삭제된 인증은 0일이며 인증 없이 조회할 수 없다") {
            val member = newMember("신규", ZoneId.of("America/New_York"))
            val promise = newPromise(member.id, "ABCD2345")
            val removed = verifyAt(promise.id, "2026-12-10T00:00:00Z").single()
            transaction.executeWithoutResult { entities.remove(entities.find(Verification::class.java, removed)) }

            val profile = summary(member.id)
            profile.path("currentStreakDays").asInt() shouldBe 0
            profile.path("longestStreakDays").asInt() shouldBe 0
            mockMvc.get(PATH).andReturn().response.status shouldBe 401
        }
    }

    private fun newMember(
        name: String,
        zone: ZoneId,
    ): User {
        return transaction.execute {
            val member = User.create(SocialProvider.APPLE, name, name, name)
            member.updateTimeZone(zone)
            entities.persist(member)
            member
        }
    }

    private fun newPromise(
        userId: String,
        inviteCode: String,
    ): Promise {
        return transaction.execute {
            val group = Group.create("모임", inviteCode)
            entities.persist(group)
            val membership = GroupMember.create(group.id, userId)
            entities.persist(membership)
            val start = LocalDate.parse("2026-11-25")
            val promise = Promise.create(membership.id, "산책 공약", 7, 1, start, today = start)
            entities.persist(promise)
            promise
        }
    }

    private fun verifyAt(
        promiseId: String,
        vararg times: String,
    ): List<String> {
        return transaction.execute {
            times.map { time ->
                val record = Verification.create(promiseId, "공원 산책을 하고 인증을 남깁니다.", Instant.parse(time))
                entities.persist(record)
                record.id
            }
        }
    }

    private fun summary(
        userId: String,
    ): JsonNode {
        val response = mockMvc.get(PATH) { with(jwt().jwt { it.subject(userId) }) }.andReturn().response
        response.status shouldBe 200

        return json.readTree(response.contentAsString).path("data")
    }

    companion object {
        private const val PATH = "/api/v1/users/me/summary"
    }
}
