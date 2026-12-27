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
import proov.domain.user.enums.SocialProvider
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.time.LocalDate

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
    private var fixtureSequence = 0

    init {
        beforeEach {
            fixtureSequence = 0

            // 서울 기준 2026-12-16 수요일 정오다. 이번 주는 12-14(월)부터 12-20(일)까지다.
            clock.reset(Instant.parse("2026-12-16T03:00:00Z"))
        }

        context("GET /api/v1/home/onboarding") {
            test("신규 회원에게 모임 참여, 공약 만들기, 첫 인증 순서로 다음 온보딩 단계를 안내한다") {
                val userId = createUser()
                getOnboarding(userId).path("nextOnboardingStep").asString() shouldBe "JOIN_OR_CREATE_GROUP"

                // 초대 코드로 들어온 회원도 모임 단계를 마친 상태에서 시작한다.
                val groupMemberId = joinGroup(createGroup(), userId)
                getOnboarding(userId).path("nextOnboardingStep").asString() shouldBe "CREATE_FIRST_PROMISE"

                createPromise(groupMemberId, monday, monday.plusDays(6))
                val response = getOnboarding(userId)
                response.path("nextOnboardingStep").asString() shouldBe "MAKE_FIRST_VERIFICATION"
                response.path("isOnboardingCompleted").asBoolean() shouldBe false
            }

            test("온보딩을 마친 회원은 모임을 나가도 온보딩 단계를 다시 받지 않는다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)
                createPromise(groupMemberId, monday, monday.plusDays(6))
                transaction.executeWithoutResult { entityManager.find(User::class.java, userId).completeOnboarding() }

                val completed = getOnboarding(userId)
                completed.path("isOnboardingCompleted").asBoolean() shouldBe true
                completed.path("nextOnboardingStep").isNull shouldBe true

                softDelete(GroupMember::class.java, groupMemberId)
                val afterLeaving = getOnboarding(userId)
                afterLeaving.path("isOnboardingCompleted").asBoolean() shouldBe true
                afterLeaving.path("nextOnboardingStep").isNull shouldBe true
            }

            test("모임에 한 번이라도 들어간 회원은 모임을 나가거나 내보내지거나 모임이 끝나도 모임 단계로 돌아가지 않는다") {
                val leftUserId = createUser()
                val endedUserId = createUser()

                // 친구의 참여는 내 참여 이력이 아니므로 모임에 들어간 적 없는 회원은 모임 단계부터 안내한다.
                val groupId = createGroup()
                joinGroup(groupId, createUser())
                getOnboarding(leftUserId).path("nextOnboardingStep").asString() shouldBe "JOIN_OR_CREATE_GROUP"

                softDelete(GroupMember::class.java, joinGroup(groupId, leftUserId))
                getOnboarding(leftUserId).path("nextOnboardingStep").asString() shouldBe "CREATE_FIRST_PROMISE"

                val endedGroupId = createGroup()
                joinGroup(endedGroupId, endedUserId)
                endGroup(endedGroupId)
                getOnboarding(endedUserId).path("nextOnboardingStep").asString() shouldBe "CREATE_FIRST_PROMISE"
            }

            test("공약을 한 번이라도 만든 회원은 공약이 끝나거나 삭제되거나 모임을 나가도 공약 단계로 돌아가지 않는다") {
                // 어제 기간이 끝난 공약
                val expiredUserId = createUser()
                createPromise(joinGroup(createGroup(), expiredUserId), today.minusDays(7), today.minusDays(1))

                // 다음 주에 시작하는 공약
                val upcomingUserId = createUser()
                createPromise(joinGroup(createGroup(), upcomingUserId), monday.plusDays(7), monday.plusDays(13))

                val deletedUserId = createUser()
                softDelete(Promise::class.java, createPromise(joinGroup(createGroup(), deletedUserId), monday, monday.plusDays(6)))

                val leftUserId = createUser()
                val leftGroupMemberId = joinGroup(createGroup(), leftUserId)
                createPromise(leftGroupMemberId, monday, monday.plusDays(6))
                softDelete(GroupMember::class.java, leftGroupMemberId)

                val endedUserId = createUser()
                val endedGroupId = createGroup()
                createPromise(joinGroup(endedGroupId, endedUserId), monday, monday.plusDays(6))
                endGroup(endedGroupId)

                listOf(expiredUserId, upcomingUserId, deletedUserId, leftUserId, endedUserId).forEach { userId ->
                    getOnboarding(userId).path("nextOnboardingStep").asString() shouldBe "MAKE_FIRST_VERIFICATION"
                }
            }

            test("같은 모임 친구의 공약은 내가 만든 공약으로 세지 않는다") {
                val userId = createUser()
                val groupId = createGroup()
                joinGroup(groupId, userId)
                createPromise(joinGroup(groupId, createUser()), monday, monday.plusDays(6))

                getOnboarding(userId).path("nextOnboardingStep").asString() shouldBe "CREATE_FIRST_PROMISE"
            }

            test("마친 단계까지만 확인해 SQL을 최대 세 번 보낸다") {
                val userId = createUser()

                // 회원을 읽고 모임 참여 이력을 확인한다. 참여한 적이 없으면 공약은 확인하지 않는다.
                countStatements { getOnboarding(userId) } shouldBe 2L

                val groupMemberId = joinGroup(createGroup(), userId)
                repeat(10) { createPromise(groupMemberId, monday, monday.plusDays(6)) }
                countStatements { getOnboarding(userId) } shouldBe 3L

                // 온보딩을 마친 회원은 회원만 읽는다.
                transaction.executeWithoutResult { entityManager.find(User::class.java, userId).completeOnboarding() }
                countStatements { getOnboarding(userId) } shouldBe 1L
            }

            test("로그인하지 않았거나 토큰의 회원이 없으면 401로 응답한다") {
                assertUnauthorized("/api/v1/home/onboarding")
            }
        }
    }

    private fun assertUnauthorized(
        path: String,
    ) {
        performGet(path, null).status shouldBe 401

        val response = performGet(path, "0000000000000")
        response.status shouldBe 401
        jsonMapper.readTree(response.contentAsByteArray).path("code").asString() shouldBe "UNAUTHORIZED"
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

    private fun getData(
        path: String,
        userId: String,
    ): JsonNode {
        val response = performGet(path, userId)
        response.status shouldBe 200

        return jsonMapper.readTree(response.contentAsByteArray).path("data")
    }

    private fun getOnboarding(
        userId: String,
    ): JsonNode {
        return getData("/api/v1/home/onboarding", userId)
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

    private fun createUser(): String {
        return transaction.execute {
            val sequence = ++fixtureSequence
            val user = User(SocialProvider.KAKAO, "home-user-$sequence", "회원$sequence")
            entityManager.persist(user)

            user.id
        }
    }

    private fun createGroup(): String {
        return transaction.execute {
            val group = Group.create("책 읽는 모임", "HM%06d".format(++fixtureSequence), 10)
            entityManager.persist(group)

            group.id
        }
    }

    private fun joinGroup(
        groupId: String,
        userId: String,
    ): String {
        return transaction.execute {
            val groupMember = GroupMember.create(groupId, userId)
            entityManager.persist(groupMember)

            groupMember.id
        }
    }

    private fun endGroup(
        groupId: String,
    ) {
        transaction.executeWithoutResult { entityManager.find(Group::class.java, groupId).markAsEnded(clock.instant()) }
    }

    // 지난 날짜에 시작한 공약도 만들 수 있게 시작일을 생성 당시의 오늘로 넘긴다.
    private fun createPromise(
        groupMemberId: String,
        startsOn: LocalDate,
        endsOn: LocalDate,
    ): String {
        return transaction.execute {
            val promise = Promise.create(groupMemberId, "책 읽기", 7, 1, startsOn, endsOn, startsOn)
            entityManager.persist(promise)

            promise.id
        }
    }

    private fun softDelete(
        entityType: Class<*>,
        id: String,
    ) {
        transaction.executeWithoutResult { entityManager.remove(entityManager.find(entityType, id)) }
    }
}
