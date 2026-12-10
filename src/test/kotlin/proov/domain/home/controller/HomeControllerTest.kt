package proov.domain.home.controller

import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.bean.override.convention.TestBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.transaction.support.TransactionTemplate
import proov.common.IntegrationSpec
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.promise.entity.Promise
import proov.domain.promise.repository.PromiseRepository
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.verification.entity.Verification
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

@ApplyExtension(SpringExtension::class)
class HomeControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val transactions: TransactionTemplate,
    @Autowired private val entityManager: EntityManager,
    @Autowired private val promiseRepository: PromiseRepository,
) : IntegrationSpec() {
    @field:TestBean(methodName = "homeClock")
    private lateinit var clock: Clock

    init {
        test("인증이 필요하며 공약이 없는 신규 회원은 빈 홈과 미완료 온보딩을 받는다") {
            getHome().status shouldBe 401
            val member = account("first")
            val home = data(getHome(member))
            home.path("today").asString() shouldBe LocalDate.now(clock.withZone(User.DEFAULT_TIME_ZONE)).toString()
            home.path("onboardingCompleted").asBoolean() shouldBe false
            home.path("promises").size() shouldBe 0
            home.path("nextOnboardingStep").asString() shouldBe "JOIN_GROUP"
            home.path("weeklyAverageAchievementRate").asInt() shouldBe 0
            home.path("calendar").size() shouldBe 7
            val joined = transactions.execute { membership(group("첫 모임", "ABC12345"), member) }
            data(getHome(member)).path("nextOnboardingStep").asString() shouldBe "CREATE_PROMISE"
            transactions.executeWithoutResult { promise(joined, "첫 공약", LocalDate.now(clock)) }
            data(getHome(member)).path("nextOnboardingStep").asString() shouldBe "VERIFY_PROMISE"
        }

        test("이번 주와 겹치지 않는 공약은 조회 대상에서 제외하고 생성한 공약이 있는 회원의 온보딩 단계를 유지한다") {
            val member = account("week")
            val today = LocalDate.now(clock.withZone(User.DEFAULT_TIME_ZONE))
            val monday = today.with(DayOfWeek.MONDAY)
            val sunday = monday.plusDays(6)
            val membership = transactions.execute { membership(group("아침 모임", "ILOU1234"), member) }
            transactions.executeWithoutResult {
                promise(membership, "지난 주", monday.minusDays(3))
                promise(membership, "다음 주", sunday.plusDays(3))
            }

            promiseRepository.findHomePromisesForWeek(member.id, monday, sunday).isEmpty() shouldBe true
            val home = data(getHome(member))
            home.path("nextOnboardingStep").asString() shouldBe "VERIFY_PROMISE"
            home.path("promises").size() shouldBe 0

            transactions.executeWithoutResult {
                promise(membership, "월요일 종료", monday.minusDays(2))
                promise(membership, "일요일 시작", sunday.plusDays(2))
            }
            promiseRepository.findHomePromisesForWeek(member.id, monday, sunday).map { it.promise.title }.toSet() shouldBe
                setOf("월요일 종료", "일요일 시작")
        }

        test("여러 모임의 내 공약을 회원 현지 자정으로 구분하고 공약 상세와 같은 실적을 반환한다") {
            val zone = ZoneId.of("America/Los_Angeles")
            val member = account("owner", zone)
            val today = LocalDate.now(clock.withZone(zone))
            val midnight = today.atStartOfDay(zone).toInstant()
            lateinit var firstPromise: String
            lateinit var secondPromise: String
            transactions.executeWithoutResult {
                entityManager.find(User::class.java, member.id).completeOnboarding()
                val firstGroup = group("첫 모임", "ABC12345")
                val secondGroup = group("둘째 모임", "ABD12345")
                val first = promise(membership(firstGroup, member), "걷기", today)
                val second = promise(membership(secondGroup, member), "독서", today)
                firstPromise = first.id
                secondPromise = second.id
                verification(first, midnight.minus(1, ChronoUnit.MICROS))
                verification(first, midnight)
                verification(first, midnight.plus(1, ChronoUnit.MICROS))
                val deleted = verification(second, midnight)
                entityManager.flush()
                entityManager.remove(deleted)
            }

            val home = data(getHome(member))
            home.path("today").asString() shouldBe "2025-03-09"
            home.path("onboardingCompleted").asBoolean() shouldBe true
            home.path("nextOnboardingStep").isNull shouldBe true
            home.path("weeklyAverageAchievementRate").asInt() shouldBe 15
            home.path("todayVerificationCount").asLong() shouldBe 2L
            home.path("tabCounts").path("all").asInt() shouldBe 2
            home.path("tabCounts").path("pending").asInt() shouldBe 1
            home.path("tabCounts").path("verified").asInt() shouldBe 1
            val week = home.path("calendar").toList()
            week.first().path("date").asString() shouldBe today.minusDays(6).toString()
            week.last().path("date").asString() shouldBe today.toString()
            week[5].path("verificationCount").asLong() shouldBe 1L
            week[6].path("verificationCount").asLong() shouldBe 2L
            week[6].path("verifiedPromiseCount").asInt() shouldBe 1
            week[6].path("ongoingPromiseCount").asInt() shouldBe 2
            val cards = home.path("promises").toList()
            cards.map { it.path("promiseId").asString() } shouldBe listOf(secondPromise, firstPromise)
            val reading = cards.first()
            reading.path("groupName").asString() shouldBe "둘째 모임"
            reading.path("verificationCount").asLong() shouldBe 0L
            reading.path("todayVerificationCount").asLong() shouldBe 0L
            reading.path("currentStreakDays").asInt() shouldBe 0

            val walking = cards.last()
            walking.path("todayVerificationCount").asLong() shouldBe 2L
            walking.path("verificationCount").asLong() shouldBe 3L
            walking.path("currentStreakDays").asInt() shouldBe 2
            val detail = data(
                mockMvc.get("/api/v1/promises/$firstPromise") {
                    with(jwt().jwt { it.subject(member.id) })
                }.andReturn().response,
            )
            listOf("verificationCount", "achievementRate", "targetVerificationCount", "currentStreakDays").forEach { field ->
                walking.path(field) shouldBe detail.path(field)
            }
        }

        test("고정 오프셋 회원의 현지 자정을 기준으로 동쪽과 서쪽 시간대의 오늘 인증을 센다") {
            for ((index, zone) in listOf("+09:00", "-05:00").map(ZoneId::of).withIndex()) {
                val member = account("fixed$index", zone)
                val today = LocalDate.now(clock.withZone(zone))
                val midnight = today.atStartOfDay(zone).toInstant()
                transactions.executeWithoutResult {
                    val group = group("고정 시간대", listOf("ABC12345", "ABD12345")[index])
                    val promise = promise(membership(group, member), "매일 실천", today)
                    verification(promise, midnight.minus(1, ChronoUnit.MICROS))
                    verification(promise, midnight)
                }
                val card = data(getHome(member)).path("promises").single()
                card.path("todayVerificationCount").asLong() shouldBe 1L
                card.path("currentStreakDays").asInt() shouldBe 2
            }
        }

        test("공약별 집계는 PostgreSQL의 단일 쿼리 매개변수 한도를 넘는 ID도 배열 하나로 조회한다") {
            val ids = List(65_536) { it.toString().padStart(13, '0') }
            val activity = promiseRepository.summarizeActivities(
                ids,
                User.DEFAULT_TIME_ZONE,
                LocalDate.now(clock),
            )
            activity.isEmpty() shouldBe true
        }

        test("다른 회원과 탈퇴한 참여, 종료되거나 삭제된 모임, 삭제된 공약을 홈에서 제외한다") {
            val owner = account("mine")
            val friend = account("friend")
            val today = LocalDate.now(clock.withZone(User.DEFAULT_TIME_ZONE))
            val visibleId = transactions.execute {
                val shared = group("함께", "ABC12345")
                val myMembership = membership(shared, owner)
                val visible = promise(myMembership, "내 공약", today)
                promise(membership(shared, friend), "친구 공약", today)
                val deleted = promise(myMembership, "삭제할 공약", today)
                val former = membership(group("나간 모임", "ABD12345"), owner)
                promise(former, "이전 참여 공약", today)
                val ended = group("종료된 모임", "ABE12345")
                promise(membership(ended, owner), "종료 모임 공약", today)
                ended.markAsEnded(clock.instant())
                val removed = group("삭제된 모임", "ABF12345")
                promise(membership(removed, owner), "삭제 모임 공약", today)
                entityManager.flush()
                entityManager.remove(deleted)
                entityManager.remove(former)
                entityManager.remove(removed)
                visible.id
            }

            val cards = data(getHome(owner)).path("promises").toList()
            cards.map { it.path("promiseId").asString() } shouldBe listOf(visibleId)
        }
    }

    private fun getHome(
        member: User? = null,
    ): MockHttpServletResponse {
        return mockMvc.get("/api/v1/home") {
            member?.let { user -> with(jwt().jwt { it.subject(user.id) }) }
        }.andReturn().response
    }

    private fun data(
        response: MockHttpServletResponse,
    ): JsonNode {
        response.status shouldBe 200

        return jsonMapper.readTree(response.contentAsByteArray).path("data")
    }

    private fun account(
        name: String,
        zone: ZoneId? = null,
    ): User {
        return transactions.execute {
            val user = User.create(SocialProvider.GOOGLE, name, name, name)
            zone?.let(user::updateTimeZone)
            entityManager.persist(user)
            user
        }
    }

    private fun group(
        name: String,
        inviteCode: String,
    ): Group {
        return Group.create(name, inviteCode, 10).also(entityManager::persist)
    }

    private fun membership(
        group: Group,
        account: User,
    ): GroupMember {
        return GroupMember.create(group.id, account.id).also(entityManager::persist)
    }

    private fun promise(
        membership: GroupMember,
        title: String,
        today: LocalDate,
    ): Promise {
        val startsOn = today.minusDays(2)

        return Promise.create(
            membership.id,
            title,
            7,
            2,
            startsOn,
            today.plusDays(2),
            startsOn,
        ).also(entityManager::persist)
    }

    private fun verification(
        promise: Promise,
        verifiedAt: Instant,
    ): Verification {
        return Verification.create(promise.id, "오늘 정한 약속대로 공약을 실천했습니다.", verifiedAt).also(entityManager::persist)
    }

    companion object {
        // 로스앤젤레스에서 서머타임이 시작된 23시간짜리 날짜의 마지막 초다.
        @JvmStatic
        fun homeClock(): Clock {
            return Clock.fixed(
                Instant.parse("2025-03-10T06:59:59Z"),
                ZoneOffset.UTC,
            )
        }
    }
}
