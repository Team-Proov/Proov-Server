package proov.domain.home.controller

import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import org.hibernate.SessionFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.mock.web.MockHttpServletResponse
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
import proov.domain.verification.entity.Verification
import proov.fixtures.DatabaseFixture
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@ApplyExtension(SpringExtension::class)
@Import(AdjustableClockConfig::class)
class HomeControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val transaction: TransactionTemplate,
    @Autowired private val entityManager: EntityManager,
    @Autowired private val clock: AdjustableClock,
) : IntegrationSpec() {
    private val monday = LocalDate.of(2026, 12, 14)
    private val today = LocalDate.of(2026, 12, 16)
    private val fixture = DatabaseFixture(transaction, entityManager, clock)

    init {
        beforeEach {
            // 서울 기준 2026-12-16 수요일 정오다. 이번 주는 12-14(월)부터 12-20(일)까지다.
            clock.reset(Instant.parse("2026-12-16T03:00:00Z"))
        }

        context("GET /api/v1/home/today-verification") {
            test("모임과 공약이 없는 신규 회원은 오늘 날짜와 0을 받는다") {
                val response = getData("/api/v1/home/today-verification", fixture.saveUser())

                response.properties().map { it.key }.toSet() shouldBe setOf("today", "verifiedPromiseCount")
                response.path("today").asString() shouldBe "2026-12-16"
                response.path("verifiedPromiseCount").asInt() shouldBe 0
            }

            test("하루 세 번이 목표인 공약은 오늘 세 번을 모두 인증했을 때 한 개로 센다") {
                val userId = fixture.saveUser()
                val groupMemberId = fixture.joinGroup(fixture.saveGroup(), userId)
                val threeTimesPromise = fixture.savePromise(groupMemberId, monday, monday.plusDays(6), dailyTargetCount = 3)

                // 어제 채운 목표는 오늘 개수에 넣지 않는다.
                repeat(3) { fixture.saveVerification(threeTimesPromise, clock.instant().minus(Duration.ofDays(1))) }
                getData("/api/v1/home/today-verification", userId).path("verifiedPromiseCount").asInt() shouldBe 0

                // 세 번째 인증에 한 개가 되고, 목표를 넘겨 인증해도 한 개로 남는다.
                for (expectedCount in listOf(0, 0, 1, 1)) {
                    fixture.saveVerification(threeTimesPromise)

                    getData("/api/v1/home/today-verification", userId).path("verifiedPromiseCount").asInt() shouldBe expectedCount
                }
            }

            test("오늘 인증한 공약 수에는 하루 목표를 채운 공약만 넣는다") {
                val userId = fixture.saveUser()
                val groupMemberId = fixture.joinGroup(fixture.saveGroup(), userId)
                val completedPromise = fixture.savePromise(groupMemberId, monday, monday.plusDays(6))
                val completedTwicePromise = fixture.savePromise(groupMemberId, monday, monday.plusDays(6), dailyTargetCount = 2)
                val halfDonePromise = fixture.savePromise(groupMemberId, monday, monday.plusDays(6), dailyTargetCount = 2)
                fixture.saveVerification(completedPromise)
                repeat(2) { fixture.saveVerification(completedTwicePromise) }
                fixture.saveVerification(halfDonePromise)

                getData("/api/v1/home/today-verification", userId).path("verifiedPromiseCount").asInt() shouldBe 2
            }

            test("오늘은 회원 시간대의 자정으로 나눈다") {
                val seoulUserId = fixture.saveUser()
                val losAngelesUserId = fixture.saveUser(ZoneId.of("America/Los_Angeles"))
                val seoulPromise = fixture.savePromise(fixture.joinGroup(fixture.saveGroup(), seoulUserId), monday, monday.plusDays(6))
                val losAngelesPromise = fixture.savePromise(fixture.joinGroup(fixture.saveGroup(), losAngelesUserId), monday, monday.plusDays(6))

                // 같은 시각이 서울에서는 수요일 정오이고 로스앤젤레스에서는 화요일 저녁이다.
                fixture.saveVerification(seoulPromise)
                fixture.saveVerification(losAngelesPromise)
                fixture.saveVerification(losAngelesPromise, Instant.parse("2026-12-15T07:59:59.999999Z"))

                // 로스앤젤레스의 12-14 23:59는 어제이므로 오늘 인증한 공약은 하나뿐이다.
                val seoulResponse = getData("/api/v1/home/today-verification", seoulUserId)
                seoulResponse.path("today").asString() shouldBe "2026-12-16"
                seoulResponse.path("verifiedPromiseCount").asInt() shouldBe 1
                val losAngelesResponse = getData("/api/v1/home/today-verification", losAngelesUserId)
                losAngelesResponse.path("today").asString() shouldBe "2026-12-15"
                losAngelesResponse.path("verifiedPromiseCount").asInt() shouldBe 1
            }

            test("일광 절약 시간이 시작되는 23시간짜리 하루의 자정에 오늘이 바뀐다") {
                val userId = fixture.saveUser(ZoneId.of("America/New_York"))
                val promiseId = fixture.savePromise(fixture.joinGroup(fixture.saveGroup(), userId), LocalDate.of(2026, 3, 2), LocalDate.of(2026, 3, 15))

                // 뉴욕의 2026-03-08은 UTC 05:00부터 다음 날 UTC 04:00 전까지다.
                clock.reset(Instant.parse("2026-03-09T03:59:59.999999Z"))
                fixture.saveVerification(promiseId, Instant.parse("2026-03-08T04:59:59.999999Z"))
                fixture.saveVerification(promiseId, Instant.parse("2026-03-08T05:00:00Z"))
                fixture.saveVerification(promiseId)

                getData("/api/v1/home/today-verification", userId).path("verifiedPromiseCount").asInt() shouldBe 1

                clock.advance(Duration.ofNanos(1_000))
                val afterMidnight = getData("/api/v1/home/today-verification", userId)
                afterMidnight.path("today").asString() shouldBe "2026-03-09"
            }

            test("종료된 모임, 나간 모임, 삭제된 공약과 인증, 다른 회원의 공약은 세지 않는다") {
                val userId = fixture.saveUser()
                val friendId = fixture.saveUser()
                val groupId = fixture.saveGroup()
                val groupMemberId = fixture.joinGroup(groupId, userId)
                fixture.saveVerification(fixture.savePromise(groupMemberId, monday, monday.plusDays(6)))
                val promiseWithDeletedVerification = fixture.savePromise(groupMemberId, monday, monday.plusDays(6))
                fixture.softDelete(Verification::class.java, fixture.saveVerification(promiseWithDeletedVerification))

                val deletedPromise = fixture.savePromise(groupMemberId, monday, monday.plusDays(6))
                fixture.saveVerification(deletedPromise)
                fixture.softDelete(Promise::class.java, deletedPromise)
                fixture.saveVerification(fixture.savePromise(fixture.joinGroup(groupId, friendId), monday, monday.plusDays(6)))
                val endedGroupId = fixture.saveGroup()
                fixture.saveVerification(fixture.savePromise(fixture.joinGroup(endedGroupId, userId), monday, monday.plusDays(6)))
                fixture.endGroup(endedGroupId)
                val leftGroupMemberId = fixture.joinGroup(fixture.saveGroup(), userId)
                fixture.saveVerification(fixture.savePromise(leftGroupMemberId, monday, monday.plusDays(6)))
                fixture.softDelete(GroupMember::class.java, leftGroupMemberId)
                val deletedGroupId = fixture.saveGroup()
                fixture.saveVerification(fixture.savePromise(fixture.joinGroup(deletedGroupId, userId), monday, monday.plusDays(6)))
                fixture.softDelete(Group::class.java, deletedGroupId)

                val response = getData("/api/v1/home/today-verification", userId)
                response.path("verifiedPromiseCount").asInt() shouldBe 1
            }

            test("공약 수와 인증 수가 늘어도 SQL 두 번으로 읽는다") {
                val userId = fixture.saveUser()
                val groupMemberId = fixture.joinGroup(fixture.saveGroup(), userId)
                repeat(10) { fixture.saveVerification(fixture.savePromise(groupMemberId, monday, monday.plusDays(6))) }

                countStatements { getData("/api/v1/home/today-verification", userId).path("verifiedPromiseCount").asInt() shouldBe 10 } shouldBe 2L
            }

            test("로그인하지 않았거나 토큰의 회원이 없으면 401로 응답한다") {
                assertUnauthorized("/api/v1/home/today-verification")
            }
        }

        context("GET /api/v1/home/onboarding") {
            test("신규 회원에게 모임 참여, 공약 만들기, 첫 인증 순서로 다음 온보딩 단계를 안내한다") {
                val userId = fixture.saveUser()
                getData("/api/v1/home/onboarding", userId).path("nextOnboardingStep").asString() shouldBe "JOIN_OR_CREATE_GROUP"

                // 초대 코드로 들어온 회원도 모임 단계를 마친 상태에서 시작한다.
                val groupMemberId = fixture.joinGroup(fixture.saveGroup(), userId)
                getData("/api/v1/home/onboarding", userId).path("nextOnboardingStep").asString() shouldBe "CREATE_FIRST_PROMISE"

                fixture.savePromise(groupMemberId, monday, monday.plusDays(6))
                val response = getData("/api/v1/home/onboarding", userId)
                response.path("nextOnboardingStep").asString() shouldBe "MAKE_FIRST_VERIFICATION"
                response.path("isOnboardingCompleted").asBoolean() shouldBe false
            }

            test("온보딩을 마친 회원은 모임을 나가도 온보딩 단계를 다시 받지 않는다") {
                val userId = fixture.saveUser()
                val groupMemberId = fixture.joinGroup(fixture.saveGroup(), userId)
                fixture.savePromise(groupMemberId, monday, monday.plusDays(6))
                transaction.executeWithoutResult { entityManager.find(User::class.java, userId).completeOnboarding() }

                val completed = getData("/api/v1/home/onboarding", userId)
                completed.path("isOnboardingCompleted").asBoolean() shouldBe true
                completed.path("nextOnboardingStep").isNull shouldBe true

                fixture.softDelete(GroupMember::class.java, groupMemberId)
                val afterLeaving = getData("/api/v1/home/onboarding", userId)
                afterLeaving.path("isOnboardingCompleted").asBoolean() shouldBe true
                afterLeaving.path("nextOnboardingStep").isNull shouldBe true
            }

            test("모임에 한 번이라도 들어간 회원은 모임을 나가거나 내보내지거나 모임이 끝나도 모임 단계로 돌아가지 않는다") {
                val leftUserId = fixture.saveUser()
                val endedUserId = fixture.saveUser()

                // 친구의 참여는 내 참여 이력이 아니므로 모임에 들어간 적 없는 회원은 모임 단계부터 안내한다.
                val groupId = fixture.saveGroup()
                fixture.joinGroup(groupId, fixture.saveUser())
                getData("/api/v1/home/onboarding", leftUserId).path("nextOnboardingStep").asString() shouldBe "JOIN_OR_CREATE_GROUP"

                fixture.softDelete(GroupMember::class.java, fixture.joinGroup(groupId, leftUserId))
                getData("/api/v1/home/onboarding", leftUserId).path("nextOnboardingStep").asString() shouldBe "CREATE_FIRST_PROMISE"

                val endedGroupId = fixture.saveGroup()
                fixture.joinGroup(endedGroupId, endedUserId)
                fixture.endGroup(endedGroupId)
                getData("/api/v1/home/onboarding", endedUserId).path("nextOnboardingStep").asString() shouldBe "CREATE_FIRST_PROMISE"
            }

            test("공약을 한 번이라도 만든 회원은 공약이 끝나거나 삭제되거나 모임을 나가도 공약 단계로 돌아가지 않는다") {
                // 어제 기간이 끝난 공약
                val expiredUserId = fixture.saveUser()
                fixture.savePromise(fixture.joinGroup(fixture.saveGroup(), expiredUserId), today.minusDays(7), today.minusDays(1))

                // 다음 주에 시작하는 공약
                val upcomingUserId = fixture.saveUser()
                fixture.savePromise(fixture.joinGroup(fixture.saveGroup(), upcomingUserId), monday.plusDays(7), monday.plusDays(13))

                val deletedUserId = fixture.saveUser()
                fixture.softDelete(Promise::class.java, fixture.savePromise(fixture.joinGroup(fixture.saveGroup(), deletedUserId), monday, monday.plusDays(6)))

                val leftUserId = fixture.saveUser()
                val leftGroupMemberId = fixture.joinGroup(fixture.saveGroup(), leftUserId)
                fixture.savePromise(leftGroupMemberId, monday, monday.plusDays(6))
                fixture.softDelete(GroupMember::class.java, leftGroupMemberId)

                val endedUserId = fixture.saveUser()
                val endedGroupId = fixture.saveGroup()
                fixture.savePromise(fixture.joinGroup(endedGroupId, endedUserId), monday, monday.plusDays(6))
                fixture.endGroup(endedGroupId)

                listOf(expiredUserId, upcomingUserId, deletedUserId, leftUserId, endedUserId).forEach { userId ->
                    getData("/api/v1/home/onboarding", userId).path("nextOnboardingStep").asString() shouldBe "MAKE_FIRST_VERIFICATION"
                }
            }

            test("같은 모임 친구의 공약은 내가 만든 공약으로 세지 않는다") {
                val userId = fixture.saveUser()
                val groupId = fixture.saveGroup()
                fixture.joinGroup(groupId, userId)
                fixture.savePromise(fixture.joinGroup(groupId, fixture.saveUser()), monday, monday.plusDays(6))

                getData("/api/v1/home/onboarding", userId).path("nextOnboardingStep").asString() shouldBe "CREATE_FIRST_PROMISE"
            }

            test("마친 단계까지만 확인해 SQL을 최대 세 번 보낸다") {
                val userId = fixture.saveUser()

                // 회원을 읽고 모임 참여 이력을 확인한다. 참여한 적이 없으면 공약은 확인하지 않는다.
                countStatements { getData("/api/v1/home/onboarding", userId) } shouldBe 2L

                val groupMemberId = fixture.joinGroup(fixture.saveGroup(), userId)
                repeat(10) { fixture.savePromise(groupMemberId, monday, monday.plusDays(6)) }
                countStatements { getData("/api/v1/home/onboarding", userId) } shouldBe 3L

                // 온보딩을 마친 회원은 회원만 읽는다.
                transaction.executeWithoutResult { entityManager.find(User::class.java, userId).completeOnboarding() }
                countStatements { getData("/api/v1/home/onboarding", userId) } shouldBe 1L
            }

            test("로그인하지 않았거나 토큰의 회원이 없으면 401로 응답한다") {
                assertUnauthorized("/api/v1/home/onboarding")
            }
        }
    }

    // 토큰이 없는 요청과 토큰의 회원이 없는 요청을 함께 확인한다.
    private fun assertUnauthorized(
        path: String,
    ) {
        for (userId in listOf(null, "0000000000000")) {
            val response = performGet(path, userId)
            response.status shouldBe 401
            jsonMapper.readTree(response.contentAsByteArray).path("code").asString() shouldBe "UNAUTHORIZED"
        }
    }

    private fun performGet(
        path: String,
        userId: String?,
    ): MockHttpServletResponse {
        val builder = get(path)
        if (userId != null) {
            builder.with(jwt().jwt { it.subject(userId) })
        }

        return mockMvc.perform(builder).andReturn().response
    }

    // 성공 응답의 data를 읽는다.
    private fun getData(
        path: String,
        userId: String,
    ): JsonNode {
        val response = performGet(path, userId)
        response.status shouldBe 200

        return jsonMapper.readTree(response.contentAsByteArray).path("data")
    }

    private fun countStatements(
        block: () -> Unit,
    ): Long {
        val statistics = entityManager.entityManagerFactory.unwrap(SessionFactory::class.java).statistics
        statistics.isStatisticsEnabled = true
        try {
            statistics.clear()
            block()

            return statistics.prepareStatementCount
        } finally {
            statistics.isStatisticsEnabled = false
        }
    }
}
