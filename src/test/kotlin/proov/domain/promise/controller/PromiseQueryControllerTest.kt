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
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@ApplyExtension(SpringExtension::class)
@Import(AdjustableClockConfig::class)
class PromiseQueryControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val transaction: TransactionTemplate,
    @Autowired private val entityManager: EntityManager,
    @Autowired private val clock: AdjustableClock,
) : IntegrationSpec() {
    private val seoul = ZoneId.of("Asia/Seoul")
    private val today = LocalDate.of(2026, 12, 12)

    init {
        beforeEach { clock.reset(Instant.parse("2026-12-12T03:00:00Z")) }

        context("공약 상세 조회 API") {
            test("작성자의 최신 설정과 남은 수정 횟수 및 빈 인증 지표를 반환한다") {
                val owner = user("owner")
                val groupId = group(owner)
                val promiseId = promise(groupId, owner.id)

                val detail = detail(owner.id, promiseId)
                detail.properties().map { it.key }.toSet() shouldBe setOf(
                    "promiseId", "groupId", "groupName", "ownerNickname", "isMine", "promiseTitle", "verificationMethods",
                    "startsOn", "endsOn", "weeklyTargetDays", "dailyTargetCount", "revisionCount", "remainingRevisionCount",
                    "verificationCount", "targetVerificationCount", "achievementRate", "currentStreakDays",
                )
                detail.path("promiseId").asString() shouldBe promiseId
                detail.path("groupId").asString() shouldBe groupId
                detail.path("groupName").asString() shouldBe "책 읽는 모임"
                detail.path("ownerNickname").asString() shouldBe "owner"
                detail.path("isMine").asBoolean() shouldBe true
                detail.path("promiseTitle").asString() shouldBe "책 읽기"
                detail.path("verificationMethods").values().map { it.asString() } shouldBe listOf("TEXT")
                detail.path("startsOn").asString() shouldBe "2026-12-12"
                detail.path("endsOn").asString() shouldBe "2027-01-08"
                detail.path("weeklyTargetDays").asInt() shouldBe 7
                detail.path("dailyTargetCount").asInt() shouldBe 1
                detail.path("revisionCount").asInt() shouldBe 0
                detail.path("remainingRevisionCount").asInt() shouldBe 3
                detail.path("verificationCount").asLong() shouldBe 0L
                detail.path("targetVerificationCount").asLong() shouldBe 28L
                detail.path("achievementRate").asInt() shouldBe 0
                detail.path("currentStreakDays").asInt() shouldBe 0
            }

            test("같은 모임 친구는 조회할 수 있지만 isMine은 false이고 종료된 모임의 공약도 계속 조회할 수 있다") {
                val owner = user("owner")
                val friend = user("friend")
                val groupId = group(owner, friend)
                val promiseId = promise(groupId, owner.id)

                detail(friend.id, promiseId).path("isMine").asBoolean() shouldBe false
                transaction.executeWithoutResult { entityManager.find(Group::class.java, groupId).markAsEnded(clock.instant()) }
                detail(friend.id, promiseId).path("ownerNickname").asString() shouldBe "owner"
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
                transaction.executeWithoutResult { entityManager.remove(membership(groupId, friend.id)) }
                mockMvc.perform(get(path(promiseId)).with(jwt().jwt { it.subject(friend.id) })).andReturn().response.status shouldBe 404
                transaction.executeWithoutResult { entityManager.remove(entityManager.find(Promise::class.java, promiseId)) }
                mockMvc.perform(get(path(promiseId)).with(jwt().jwt { it.subject(owner.id) })).andReturn().response.status shouldBe 404
            }

            test("수정 전 인증도 누적하고 부분 주차의 목표와 현재 연속 인증 일수를 계산한다") {
                val owner = user("owner")
                val start = LocalDate.of(2026, 12, 5)
                val promiseId = promise(group(owner), owner.id, start, start.plusDays(9), 2, 2)
                for (days in listOf(1L, 1L, 2L, 4L)) {
                    verification(promiseId, today.minusDays(days).atTime(12, 0).atZone(seoul).toInstant())
                }

                val detail = detail(owner.id, promiseId)
                detail.path("verificationCount").asLong() shouldBe 4L
                detail.path("targetVerificationCount").asLong() shouldBe 10L
                detail.path("achievementRate").asInt() shouldBe 40
                detail.path("currentStreakDays").asInt() shouldBe 2
            }

            test("연속 인증 일수의 오늘은 조회한 회원이 아닌 작성자의 시간대로 정하고 같은 날은 한 번만 센다") {
                val losAngeles = ZoneId.of("America/Los_Angeles")
                val owner = user("owner", losAngeles)
                val seoulFriend = user("friend")
                val promiseId = promise(group(owner, seoulFriend), owner.id)

                // 서울은 12일 정오지만 작성자가 있는 로스앤젤레스는 11일 저녁이다. 로스앤젤레스의 10일 0시는 08:00Z다.
                verification(promiseId, Instant.parse("2026-12-10T07:59:59Z"), losAngeles)
                verification(promiseId, Instant.parse("2026-12-10T08:00:00Z"), losAngeles)
                verification(promiseId, Instant.parse("2026-12-10T08:00:01Z"), losAngeles)

                // 조회한 친구의 서울 날짜를 오늘로 삼으면 어제인 11일에 인증이 없어 0일이 된다.
                for (viewerId in listOf(owner.id, seoulFriend.id)) {
                    val detail = detail(viewerId, promiseId)
                    detail.path("verificationCount").asLong() shouldBe 3L
                    detail.path("currentStreakDays").asInt() shouldBe 2
                }
            }

            test("작성자가 시간대를 옮겨도 지난 인증의 날짜를 다시 계산하지 않아 연속 인증 일수가 바뀌지 않는다") {
                val rome = ZoneId.of("Europe/Rome")
                val owner = user("owner", rome)
                val promiseId = promise(group(owner), owner.id, today.minusDays(7))

                // 로마에서 9일 밤과 11일 낮에 인증했다. 서울 시각으로 다시 나누면 10일과 11일이 되어 이틀 연속으로 보인다.
                verification(promiseId, Instant.parse("2026-12-09T20:00:00Z"), rome)
                verification(promiseId, Instant.parse("2026-12-11T10:00:00Z"), rome)
                detail(owner.id, promiseId).path("currentStreakDays").asInt() shouldBe 1

                transaction.executeWithoutResult { entityManager.find(User::class.java, owner.id).updateTimeZone(seoul) }
                val detail = detail(owner.id, promiseId)
                detail.path("currentStreakDays").asInt() shouldBe 1
                detail.path("verificationCount").asLong() shouldBe 2L
            }

            test("시간대를 정하지 않은 작성자는 서울 자정으로 날짜를 나눈다") {
                val owner = user("owner")
                val promiseId = promise(group(owner), owner.id)
                val seoulMidnight = today.atStartOfDay(seoul).toInstant()
                verification(promiseId, seoulMidnight.minusSeconds(1))
                verification(promiseId, seoulMidnight)

                detail(owner.id, promiseId).path("currentStreakDays").asInt() shouldBe 2
            }

            test("오늘 인증이 없어도 어제까지 이어진 일수는 유지하고 어제도 없으면 0으로 돌아간다") {
                val owner = user("owner")
                val promiseId = promise(group(owner), owner.id, today.minusDays(7))
                for (days in listOf(1L, 2L, 3L, 5L)) {
                    verification(promiseId, today.minusDays(days).atTime(12, 0).atZone(seoul).toInstant())
                }

                detail(owner.id, promiseId).path("currentStreakDays").asInt() shouldBe 3
                clock.advance(Duration.ofDays(1))
                val detail = detail(owner.id, promiseId)
                detail.path("currentStreakDays").asInt() shouldBe 0
                detail.path("verificationCount").asLong() shouldBe 4L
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
                detail.path("currentStreakDays").asInt() shouldBe 1
            }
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
        timeZone: ZoneId? = null,
    ): User {
        return transaction.execute {
            val user = User.create(SocialProvider.GOOGLE, nickname, nickname)
            timeZone?.let(user::updateTimeZone)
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
        end: LocalDate = start.plusDays(27),
        weeklyDays: Int = 7,
        dailyCount: Int = 1,
    ): String {
        return transaction.execute {
            val promise = Promise.create(membership(groupId, userId).id, "책 읽기", weeklyDays, dailyCount, start, end, start)
            entityManager.persist(promise)
            promise.id
        }
    }

    private fun membership(
        groupId: String,
        userId: String,
    ): GroupMember {
        return entityManager.createQuery("from GroupMember where groupId = :groupId and userId = :userId", GroupMember::class.java)
            .setParameter("groupId", groupId).setParameter("userId", userId).singleResult
    }

    private fun verification(
        promiseId: String,
        verifiedAt: Instant,
        timeZone: ZoneId = seoul,
    ): String {
        return transaction.execute {
            val verifiedOn = verifiedAt.atZone(timeZone).toLocalDate()
            val verification = Verification.create(promiseId, "이전 설정에서도 기록한 책 읽기 인증입니다.", verifiedAt, verifiedOn)
            entityManager.persist(verification)
            verification.id
        }
    }
}
