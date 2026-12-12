package proov.domain.promise.controller

import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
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
import java.time.ZoneOffset

@ApplyExtension(SpringExtension::class)
@Import(AdjustableClockConfig::class)
class PromiseQueryControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val transaction: TransactionTemplate,
    @Autowired private val entityManager: EntityManager,
    @Autowired private val clock: AdjustableClock,
) : IntegrationSpec() {
    private val today = LocalDate.of(2026, 12, 12)

    init {
        beforeEach { clock.reset(Instant.parse("2026-12-12T03:00:00Z")) }

        test("작성자의 최신 설정과 남은 수정 횟수 및 빈 인증 지표를 반환한다") {
            val owner = user("owner")
            val groupId = group(owner)
            val promiseId = promise(groupId, owner.id)
            val detail = detail(owner.id, promiseId)
            detail.path("groupId").asString() shouldBe groupId
            detail.path("groupName").asString() shouldBe "책 읽는 모임"
            detail.path("ownerNickname").asString() shouldBe "owner"
            detail.path("promiseTitle").asString() shouldBe "책 읽기"
            detail.path("mine").asBoolean() shouldBe true
            detail.path("remainingRevisionCount").asInt() shouldBe 3
            detail.path("verificationCount").asLong() shouldBe 0L
            detail.path("currentStreakDays").asInt() shouldBe 0
            detail.path("achievementRate").asInt() shouldBe 0
            detail.path("verificationMethods").values().map { it.asString() } shouldBe listOf("TEXT")
        }

        test("같은 모임 친구는 조회할 수 있지만 mine은 false이다") {
            val owner = user("owner")
            val friend = user("friend")
            val promiseId = promise(group(owner, friend), owner.id)

            detail(friend.id, promiseId).path("mine").asBoolean() shouldBe false
        }

        test("모임 외부 회원과 없는 공약은 같은 404로 응답한다") {
            val owner = user("owner")
            val outsider = user("outsider")
            val promiseId = promise(group(owner), owner.id)
            for ((userId, id) in listOf(outsider.id to promiseId, owner.id to "missing-promise")) {
                val response = mockMvc.perform(get(path(id)).with(jwt().jwt { it.subject(userId) })).andReturn().response
                response.status shouldBe 404
                jsonMapper.readTree(response.contentAsByteArray).path("code").asString() shouldBe "PROMISE_NOT_FOUND"
            }
        }

        test("로그인하지 않았거나 JWT의 회원이 없으면 401로 응답한다") {
            mockMvc.perform(get(path("missing"))).andReturn().response.status shouldBe 401
            mockMvc.perform(get(path("missing")).with(jwt().jwt { it.subject("missing-user") })).andReturn().response.status shouldBe 401
        }

        test("삭제한 공약과 현재 모임 참여를 종료한 회원에게는 상세를 노출하지 않는다") {
            val owner = user("owner")
            val friend = user("friend")
            val groupId = group(owner, friend)
            val promiseId = promise(groupId, owner.id)
            transaction.executeWithoutResult {
                val membership = entityManager.createQuery("from GroupMember where groupId = :groupId and userId = :userId", GroupMember::class.java)
                    .setParameter("groupId", groupId).setParameter("userId", friend.id).singleResult
                entityManager.remove(membership)
            }
            mockMvc.perform(get(path(promiseId)).with(jwt().jwt { it.subject(friend.id) })).andReturn().response.status shouldBe 404
            transaction.executeWithoutResult { entityManager.remove(entityManager.find(Promise::class.java, promiseId)) }
            mockMvc.perform(get(path(promiseId)).with(jwt().jwt { it.subject(owner.id) })).andReturn().response.status shouldBe 404
        }

        test("수정 전 인증도 누적하고 부분 주차의 목표와 현재 연속 인증 일수를 계산한다") {
            val owner = user("owner")
            val start = LocalDate.of(2026, 12, 5)
            val promiseId = promise(group(owner), owner.id, start, start.plusDays(9), 2, 2)
            for (days in listOf(1L, 1L, 2L, 4L)) {
                verification(promiseId, today.minusDays(days).atStartOfDay(ZoneOffset.UTC).plusMinutes(1).toInstant())
            }
            val detail = detail(owner.id, promiseId)
            detail.path("verificationCount").asLong() shouldBe 4L
            detail.path("targetVerificationCount").asLong() shouldBe 10L
            detail.path("achievementRate").asInt() shouldBe 40
            detail.path("currentStreakDays").asInt() shouldBe 2
        }

        test("UTC 자정 전후 인증을 다른 날짜로 계산하고 같은 날짜는 한 번만 센다") {
            val owner = user("owner")
            val promiseId = promise(group(owner), owner.id)
            val midnight = today.atStartOfDay(ZoneOffset.UTC).toInstant()
            verification(promiseId, midnight.minusSeconds(1))
            verification(promiseId, midnight)
            verification(promiseId, midnight.plusSeconds(1))

            detail(owner.id, promiseId).path("currentStreakDays").asInt() shouldBe 2
        }

        test("목표 초과 인증을 누적하되 달성률은 100을 넘기지 않고 삭제한 인증은 제외한다") {
            val owner = user("owner")
            val promiseId = promise(group(owner), owner.id, today, today.plusDays(2))
            repeat(4) { verification(promiseId, clock.instant()) }
            val removedId = verification(promiseId, clock.instant())
            transaction.executeWithoutResult { entityManager.remove(entityManager.find(Verification::class.java, removedId)) }

            val detail = detail(owner.id, promiseId)
            detail.path("verificationCount").asLong() shouldBe 4L
            detail.path("targetVerificationCount").asLong() shouldBe 3L
            detail.path("achievementRate").asInt() shouldBe 100
        }
    }

    private fun path(
        promiseId: String,
    ): String {
        return "/api/v1/promises/$promiseId"
    }

    private fun detail(
        userId: String,
        promiseId: String,
    ): JsonNode {
        val response = mockMvc.perform(get(path(promiseId)).with(jwt().jwt { it.subject(userId) })).andReturn().response
        response.status shouldBe 200

        return jsonMapper.readTree(response.contentAsByteArray).path("data")
    }

    private fun user(
        nickname: String,
    ): User {
        return transaction.execute {
            val user = User.create(SocialProvider.GOOGLE, nickname, nickname)
            entityManager.persist(user)
            user
        }
    }

    private fun group(
        vararg users: User,
    ): String {
        return transaction.execute {
            val group = Group.create("책 읽는 모임", "ABC12345", 10)
            entityManager.persist(group)
            users.forEach { entityManager.persist(GroupMember.create(group.id, it.id)) }
            group.id
        }
    }

    private fun promise(
        groupId: String,
        userId: String,
        start: LocalDate = today,
        end: LocalDate = today.plusDays(27),
        weeklyDays: Int = 7,
        dailyCount: Int = 1,
    ): String {
        return transaction.execute {
            val membership = entityManager.createQuery("from GroupMember where groupId = :groupId and userId = :userId", GroupMember::class.java)
                .setParameter("groupId", groupId).setParameter("userId", userId).singleResult
            val promise = Promise.create(membership.id, "책 읽기", weeklyDays, dailyCount, start, end, start)
            entityManager.persist(promise)
            promise.id
        }
    }

    private fun verification(
        promiseId: String,
        verifiedAt: Instant,
    ): String {
        return transaction.execute {
            val verification = Verification.create(promiseId, "이전 설정에서도 기록한 책 읽기 인증입니다.", verifiedAt)
            entityManager.persist(verification)
            verification.id
        }
    }
}
