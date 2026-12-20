package proov.domain.user.controller

import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.transaction.support.TransactionTemplate
import proov.common.IntegrationSpec
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.promise.entity.Promise
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.JsonNode

@ApplyExtension(SpringExtension::class)
class OnboardingControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val transaction: TransactionTemplate,
    @Autowired private val entityManager: EntityManager,
) : IntegrationSpec() {
    private val monday = LocalDate.of(2026, 12, 14)
    private var fixtureSequence = 0

    init {
        context("내 온보딩 상태 조회 API") {
            test("신규 회원에게 모임 참여, 공약 만들기, 첫 인증 순서로 다음 온보딩 단계를 안내한다") {
                val userId = createUser()
                onboarding(userId).path("nextOnboardingStep").asString() shouldBe "JOIN_GROUP"

                // 초대 코드로 들어온 회원도 모임 단계를 마친 상태에서 시작한다.
                val groupMemberId = joinGroup(createGroup(), userId)
                onboarding(userId).path("nextOnboardingStep").asString() shouldBe "CREATE_PROMISE"

                createPromise(groupMemberId, monday, monday.plusDays(6))
                val response = onboarding(userId)
                response.path("nextOnboardingStep").asString() shouldBe "VERIFY_PROMISE"
                response.path("onboardingCompleted").asBoolean() shouldBe false
            }

            test("온보딩을 마친 회원은 모임을 나가도 온보딩 단계를 다시 받지 않는다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)
                createPromise(groupMemberId, monday, monday.plusDays(6))
                transaction.executeWithoutResult { entityManager.find(User::class.java, userId).completeOnboarding() }

                val completed = onboarding(userId)
                completed.path("onboardingCompleted").asBoolean() shouldBe true
                completed.path("nextOnboardingStep").isNull shouldBe true

                softDelete(GroupMember::class.java, groupMemberId)
                val afterLeaving = onboarding(userId)
                afterLeaving.path("onboardingCompleted").asBoolean() shouldBe true
                afterLeaving.path("nextOnboardingStep").isNull shouldBe true
            }

            test("온보딩 단계는 진행 중인 모임과 그 안의 내 공약만으로 판단한다") {
                val userId = createUser()
                val friendId = createUser()

                // 종료된 모임과 이미 나간 모임에 공약이 있어도 진행 중인 모임이 없으면 모임 단계부터 안내한다.
                val endedGroupId = createGroup()
                createPromise(joinGroup(endedGroupId, userId), monday, monday.plusDays(6))
                endGroup(endedGroupId)
                val leftGroupMemberId = joinGroup(createGroup(), userId)
                createPromise(leftGroupMemberId, monday, monday.plusDays(6))
                softDelete(GroupMember::class.java, leftGroupMemberId)
                onboarding(userId).path("nextOnboardingStep").asString() shouldBe "JOIN_GROUP"

                // 친구의 공약과 삭제한 내 공약은 내가 만든 공약으로 세지 않는다.
                val groupId = createGroup()
                val groupMemberId = joinGroup(groupId, userId)
                createPromise(joinGroup(groupId, friendId), monday, monday.plusDays(6))
                softDelete(Promise::class.java, createPromise(groupMemberId, monday, monday.plusDays(6)))
                onboarding(userId).path("nextOnboardingStep").asString() shouldBe "CREATE_PROMISE"

                // 다음 주에 시작해 아직 홈 목록에 없는 공약도 만든 공약으로 인정한다.
                createPromise(groupMemberId, monday.plusDays(7), monday.plusDays(13))
                val response = onboarding(userId)
                response.path("nextOnboardingStep").asString() shouldBe "VERIFY_PROMISE"
            }

            test("로그인하지 않으면 401로 응답한다") {
                mockMvc.perform(get("/api/v1/users/me/onboarding")).andReturn().response.status shouldBe 401
            }
        }
    }

    private fun onboarding(
        userId: String,
    ): JsonNode {
        val response = mockMvc.perform(get("/api/v1/users/me/onboarding").with(jwt().jwt { it.subject(userId) })).andReturn().response
        response.status shouldBe 200

        return jsonMapper.readTree(response.contentAsByteArray).path("data")
    }

    private fun createUser(
        timeZone: ZoneId? = null,
    ): String {
        return transaction.execute {
            val sequence = ++fixtureSequence
            val user = User(SocialProvider.KAKAO, "onboarding-user-$sequence", "회원$sequence")
            timeZone?.let(user::updateTimeZone)
            entityManager.persist(user)

            user.id
        }
    }

    private fun createGroup(
        name: String = "책 읽는 모임",
    ): String {
        return transaction.execute {
            val group = Group.create(name, "ON%06d".format(++fixtureSequence), 10)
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
        transaction.executeWithoutResult { entityManager.find(Group::class.java, groupId).markAsEnded(Instant.now()) }
    }

    // 지난 날짜에 시작한 공약도 만들 수 있게 시작일을 생성 당시의 오늘로 넘긴다.
    private fun createPromise(
        groupMemberId: String,
        startsOn: LocalDate,
        endsOn: LocalDate,
        weeklyTargetDays: Int = 7,
        dailyTargetCount: Int = 1,
    ): String {
        return transaction.execute {
            val promise = Promise.create(groupMemberId, "책 읽기", weeklyTargetDays, dailyTargetCount, startsOn, endsOn, startsOn)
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
