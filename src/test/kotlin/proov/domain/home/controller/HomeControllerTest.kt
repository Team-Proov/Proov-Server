package proov.domain.home.controller

import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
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
import proov.domain.verification.entity.Verification
import proov.global.common.time.TimeZones
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.JsonNode

@ApplyExtension(SpringExtension::class)
@Import(AdjustableClockConfig::class)
class HomeControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val transaction: TransactionTemplate,
    @Autowired private val entityManager: EntityManager,
    @Autowired private val clock: AdjustableClock,
) : IntegrationSpec() {
    private val seoul = ZoneId.of("Asia/Seoul")
    private val monday = LocalDate.of(2026, 12, 14)
    private val today = LocalDate.of(2026, 12, 16)
    private var fixtureSequence = 0

    init {
        beforeEach {
            fixtureSequence = 0

            // 서울 기준 2026-12-16 수요일 정오다. 이번 주는 12-14(월)부터 12-20(일)까지다.
            clock.reset(Instant.parse("2026-12-16T03:00:00Z"))
        }

        context("홈 조회 API") {
            test("모임과 공약이 없는 신규 회원은 0으로 채운 홈과 월요일부터 일요일까지의 캘린더를 받는다") {
                val home = home(createUser())

                home.properties().map { it.key }.toSet() shouldBe setOf(
                    "today", "todayVerificationCount", "weeklyAverageAchievementRate", "calendar", "onboardingCompleted", "nextOnboardingStep", "promises",
                )
                home.path("today").asString() shouldBe "2026-12-16"
                home.path("todayVerificationCount").asInt() shouldBe 0
                home.path("weeklyAverageAchievementRate").asInt() shouldBe 0
                home.path("onboardingCompleted").asBoolean() shouldBe false
                home.path("nextOnboardingStep").asString() shouldBe "JOIN_GROUP"
                home.path("promises").isEmpty shouldBe true

                val calendar = home.path("calendar").values()
                calendar.map { it.path("date").asString() } shouldBe listOf(
                    "2026-12-14", "2026-12-15", "2026-12-16", "2026-12-17", "2026-12-18", "2026-12-19", "2026-12-20",
                )
                for (day in calendar) {
                    day.properties().map { it.key }.toSet() shouldBe setOf("date", "verificationCount", "verifiedPromiseCount", "ongoingPromiseCount")
                    calendarDay(home, day.path("date").asString()) shouldBe listOf(0, 0, 0)
                }
            }

            test("신규 회원에게 모임 참여, 공약 만들기, 첫 인증 순서로 다음 온보딩 단계를 안내한다") {
                val userId = createUser()
                home(userId).path("nextOnboardingStep").asString() shouldBe "JOIN_GROUP"

                // 초대 코드로 들어온 회원도 모임 단계를 마친 상태에서 시작한다.
                val groupMemberId = joinGroup(createGroup(), userId)
                home(userId).path("nextOnboardingStep").asString() shouldBe "CREATE_PROMISE"

                createPromise(groupMemberId, monday, monday.plusDays(6))
                val home = home(userId)
                home.path("nextOnboardingStep").asString() shouldBe "VERIFY_PROMISE"
                home.path("onboardingCompleted").asBoolean() shouldBe false
            }

            test("온보딩을 마친 회원은 모임을 나가도 온보딩 단계를 다시 받지 않는다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)
                createPromise(groupMemberId, monday, monday.plusDays(6))
                transaction.executeWithoutResult { entityManager.find(User::class.java, userId).completeOnboarding() }

                val completed = home(userId)
                completed.path("onboardingCompleted").asBoolean() shouldBe true
                completed.path("nextOnboardingStep").isNull shouldBe true

                softDelete(GroupMember::class.java, groupMemberId)
                val afterLeaving = home(userId)
                afterLeaving.path("onboardingCompleted").asBoolean() shouldBe true
                afterLeaving.path("nextOnboardingStep").isNull shouldBe true
                afterLeaving.path("promises").isEmpty shouldBe true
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
                home(userId).path("nextOnboardingStep").asString() shouldBe "JOIN_GROUP"

                // 친구의 공약과 삭제한 내 공약은 내가 만든 공약으로 세지 않는다.
                val groupId = createGroup()
                val groupMemberId = joinGroup(groupId, userId)
                createPromise(joinGroup(groupId, friendId), monday, monday.plusDays(6))
                softDelete(Promise::class.java, createPromise(groupMemberId, monday, monday.plusDays(6)))
                home(userId).path("nextOnboardingStep").asString() shouldBe "CREATE_PROMISE"

                // 다음 주에 시작해 아직 홈 목록에 없는 공약도 만든 공약으로 인정한다.
                createPromise(groupMemberId, monday.plusDays(7), monday.plusDays(13))
                val home = home(userId)
                home.path("nextOnboardingStep").asString() shouldBe "VERIFY_PROMISE"
                home.path("promises").isEmpty shouldBe true
            }

            test("주간 평균 달성률은 이번 주에 기간이 걸치는 공약의 달성률만 평균해 반올림한다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)

                // 지난주 일요일에 끝난 공약은 100%를 채웠어도, 다음 주 월요일에 시작하는 공약은 0%여도 평균에 넣지 않는다.
                val endedLastWeek = createPromise(groupMemberId, monday.minusDays(7), monday.minusDays(1))
                repeat(7) { createVerification(endedLastWeek, noon(monday.minusDays(4))) }
                createPromise(groupMemberId, monday.plusDays(7), monday.plusDays(13))

                // 이번 주 월요일에 끝나는 공약은 목표 7회 중 4회로 57%, 이번 주 일요일에 시작하는 공약은 0%다.
                val endsOnMonday = createPromise(groupMemberId, monday.minusDays(6), monday)
                repeat(4) { createVerification(endsOnMonday, noon(monday.minusDays(4))) }
                createPromise(groupMemberId, monday.plusDays(6), monday.plusDays(12))

                // (57 + 0) / 2 = 28.5를 반올림한다. 두 공약 모두 오늘은 기간 밖이라 목록에는 없다.
                val home = home(userId)
                home.path("weeklyAverageAchievementRate").asInt() shouldBe 29
                home.path("promises").isEmpty shouldBe true
                calendarDay(home, "2026-12-14") shouldBe listOf(0, 0, 1)
                calendarDay(home, "2026-12-16") shouldBe listOf(0, 0, 0)
                calendarDay(home, "2026-12-20") shouldBe listOf(0, 0, 1)
            }

            test("공약 목록에는 오늘이 기간 안인 공약만 담고 종료일과 시작일 당일도 포함한다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)
                createPromise(groupMemberId, today.minusDays(3), today.minusDays(1))
                createPromise(groupMemberId, today.plusDays(1), today.plusDays(3))
                val endsToday = createPromise(groupMemberId, today.minusDays(2), today)
                val startsToday = createPromise(groupMemberId, today, today.plusDays(2))

                val home = home(userId)
                home.path("promises").values().map { it.path("promiseId").asString() } shouldBe listOf(startsToday, endsToday)

                // 어제 끝난 공약과 내일 시작하는 공약도 이번 주 캘린더에는 그 기간만큼 반영한다.
                calendarDay(home, "2026-12-15") shouldBe listOf(0, 0, 2)
                calendarDay(home, "2026-12-16") shouldBe listOf(0, 0, 2)
                calendarDay(home, "2026-12-19") shouldBe listOf(0, 0, 1)
                calendarDay(home, "2026-12-20") shouldBe listOf(0, 0, 0)
            }

            test("최근에 참여한 모임의 공약부터, 같은 모임 안에서는 최근에 만든 공약부터 정렬한다") {
                val userId = createUser()
                val earlierGroupMemberId = joinGroup(createGroup("먼저 참여한 모임"), userId)
                val laterGroupMemberId = joinGroup(createGroup("나중에 참여한 모임"), userId)

                // 공약을 만든 순서와 관계없이 나중에 참여한 모임의 공약이 먼저 온다.
                val firstInLaterGroup = createPromise(laterGroupMemberId, monday, monday.plusDays(6))
                val onlyInEarlierGroup = createPromise(earlierGroupMemberId, monday, monday.plusDays(6))
                val secondInLaterGroup = createPromise(laterGroupMemberId, monday, monday.plusDays(6))

                val promises = home(userId).path("promises").values()
                promises.map { it.path("promiseId").asString() } shouldBe listOf(secondInLaterGroup, firstInLaterGroup, onlyInEarlierGroup)
                promises.map { it.path("groupName").asString() } shouldBe listOf("나중에 참여한 모임", "나중에 참여한 모임", "먼저 참여한 모임")
            }

            test("오늘 인증 수가 하루 목표에 못 미치면 인증 전이고 목표를 채우면 완료다") {
                val userId = createUser()
                val groupId = createGroup("아침 모임")
                val promiseId = createPromise(joinGroup(groupId, userId), monday, monday.plusDays(6), dailyTargetCount = 2)
                createVerification(promiseId, noon(today.minusDays(1)))
                createVerification(promiseId)

                // 하루 두 번이 목표인 공약에 오늘 한 번만 인증하면 아직 인증 전이다. 어제 인증은 오늘 인증 수에 넣지 않는다.
                val pending = home(userId)
                pending.path("todayVerificationCount").asInt() shouldBe 1
                val pendingCard = pending.path("promises").single()
                pendingCard.properties().map { it.key }.toSet() shouldBe setOf(
                    "promiseId", "promiseTitle", "groupId", "groupName", "weeklyTargetDays", "dailyTargetCount", "todayVerificationCount", "achievementRate", "isCompletedToday",
                )
                pendingCard.path("promiseId").asString() shouldBe promiseId
                pendingCard.path("promiseTitle").asString() shouldBe "책 읽기"
                pendingCard.path("groupId").asString() shouldBe groupId
                pendingCard.path("groupName").asString() shouldBe "아침 모임"
                pendingCard.path("weeklyTargetDays").asInt() shouldBe 7
                pendingCard.path("dailyTargetCount").asInt() shouldBe 2
                pendingCard.path("todayVerificationCount").asInt() shouldBe 1
                pendingCard.path("isCompletedToday").asBoolean() shouldBe false

                // 두 번째 인증으로 하루 목표를 채우면 완료가 되고, 목표보다 많이 인증해도 완료를 유지한다.
                createVerification(promiseId)
                home(userId).path("promises").single().path("isCompletedToday").asBoolean() shouldBe true
                createVerification(promiseId)
                val completed = home(userId)
                completed.path("todayVerificationCount").asInt() shouldBe 3
                completed.path("promises").single().path("todayVerificationCount").asInt() shouldBe 3
                completed.path("promises").single().path("isCompletedToday").asBoolean() shouldBe true
            }

            test("캘린더는 날짜마다 올린 인증 수와 인증한 공약 수, 그날이 기간에 드는 공약 수를 센다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)

                // 수요일에 끝나는 공약과 수요일에 시작하는 공약이 수요일 하루만 겹친다.
                val endsOnWednesday = createPromise(groupMemberId, today.minusDays(6), today)
                val startsOnWednesday = createPromise(groupMemberId, today, today.plusDays(6))
                createVerification(endsOnWednesday, noon(monday.minusDays(1)))
                repeat(2) { createVerification(endsOnWednesday, noon(monday)) }
                createVerification(endsOnWednesday, noon(monday.plusDays(1)))
                createVerification(endsOnWednesday)
                createVerification(startsOnWednesday)

                // 지난주 일요일 인증은 이번 주 캘린더에 넣지 않는다.
                val home = home(userId)
                calendarDay(home, "2026-12-14") shouldBe listOf(2, 1, 1)
                calendarDay(home, "2026-12-15") shouldBe listOf(1, 1, 1)
                calendarDay(home, "2026-12-16") shouldBe listOf(2, 2, 2)
                for (date in listOf("2026-12-17", "2026-12-18", "2026-12-19", "2026-12-20")) {
                    calendarDay(home, date) shouldBe listOf(0, 0, 1)
                }
                home.path("todayVerificationCount").asInt() shouldBe 2
            }

            test("달성률은 공약 전체 기간의 누적 인증으로 계산하고 목표를 넘겨도 100을 넘지 않는다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)

                // 주 3일 하루 2회로 2주를 진행하면 목표는 12회다. 지난주 3회와 이번 주 2회를 합친 5회는 42%다.
                val twoWeeks = createPromise(groupMemberId, monday.minusDays(7), monday.plusDays(6), weeklyTargetDays = 3, dailyTargetCount = 2)
                repeat(3) { createVerification(twoWeeks, noon(monday.minusDays(5))) }
                repeat(2) { createVerification(twoWeeks, noon(monday)) }

                // 3일 동안 하루 1회가 목표인 공약은 4회를 인증해도 100%다.
                val overAchieved = createPromise(groupMemberId, monday, monday.plusDays(2))
                repeat(4) { createVerification(overAchieved, noon(monday)) }

                val home = home(userId)
                val achievementRates = home.path("promises").values().associate { it.path("promiseId").asString() to it.path("achievementRate").asInt() }
                achievementRates shouldBe mapOf(twoWeeks to 42, overAchieved to 100)
                home.path("weeklyAverageAchievementRate").asInt() shouldBe 71
            }

            test("인증 날짜는 회원 시간대의 자정으로 나눈다") {
                val userId = createUser()
                val promiseId = createPromise(joinGroup(createGroup(), userId), monday, monday.plusDays(6))

                // UTC 14:59:59.999999는 서울의 화요일 마지막 순간이고 UTC 15:00:00은 수요일 0시다.
                createVerification(promiseId, Instant.parse("2026-12-15T14:59:59.999999Z"))
                createVerification(promiseId, Instant.parse("2026-12-15T15:00:00Z"))

                val home = home(userId)
                calendarDay(home, "2026-12-15") shouldBe listOf(1, 1, 1)
                calendarDay(home, "2026-12-16") shouldBe listOf(1, 1, 1)
                home.path("todayVerificationCount").asInt() shouldBe 1
                home.path("promises").single().path("todayVerificationCount").asInt() shouldBe 1
            }

            test("일요일에서 월요일로 넘어가는 회원 시간대의 자정에 이번 주가 바뀐다") {
                val userId = createUser()
                val promiseId = createPromise(joinGroup(createGroup(), userId), monday.minusDays(7), monday.plusDays(20))

                // 서울의 일요일 마지막 순간이다. 지난주 일요일의 마지막 인증은 빼고 이번 주 월요일 0시 인증부터 센다.
                clock.reset(Instant.parse("2026-12-20T14:59:59.999999Z"))
                createVerification(promiseId, Instant.parse("2026-12-13T14:59:59.999999Z"))
                createVerification(promiseId, Instant.parse("2026-12-13T15:00:00Z"))
                createVerification(promiseId)

                val sundayHome = home(userId)
                sundayHome.path("today").asString() shouldBe "2026-12-20"
                calendarDay(sundayHome, "2026-12-14") shouldBe listOf(1, 1, 1)
                calendarDay(sundayHome, "2026-12-20") shouldBe listOf(1, 1, 1)
                sundayHome.path("todayVerificationCount").asInt() shouldBe 1

                // 1마이크로초 뒤 월요일 0시가 되면 새 주의 빈 캘린더로 바뀐다. 28회 중 3회인 누적 달성률은 그대로다.
                clock.advance(Duration.ofNanos(1_000))
                val mondayHome = home(userId)
                mondayHome.path("today").asString() shouldBe "2026-12-21"
                mondayHome.path("calendar").first().path("date").asString() shouldBe "2026-12-21"
                calendarDay(mondayHome, "2026-12-21") shouldBe listOf(0, 0, 1)
                mondayHome.path("todayVerificationCount").asInt() shouldBe 0
                mondayHome.path("promises").single().path("achievementRate").asInt() shouldBe 11
            }

            test("같은 시각이라도 회원마다 자기 시간대의 오늘과 이번 주를 받는다") {
                val seoulUserId = createUser()
                val losAngelesUserId = createUser(ZoneId.of("America/Los_Angeles"))
                val promiseId = createPromise(joinGroup(createGroup(), losAngelesUserId), monday.minusDays(7), monday.plusDays(6))

                // 로스앤젤레스는 아직 화요일 저녁이다. 인증도 그곳의 자정인 UTC 08:00을 기준으로 지난주 일요일, 월요일, 화요일로 나뉜다.
                createVerification(promiseId, Instant.parse("2026-12-14T07:59:59.999999Z"))
                createVerification(promiseId, Instant.parse("2026-12-15T07:59:59.999999Z"))
                createVerification(promiseId, Instant.parse("2026-12-15T08:00:00Z"))

                home(seoulUserId).path("today").asString() shouldBe "2026-12-16"
                val home = home(losAngelesUserId)
                home.path("today").asString() shouldBe "2026-12-15"
                calendarDay(home, "2026-12-14") shouldBe listOf(1, 1, 1)
                calendarDay(home, "2026-12-15") shouldBe listOf(1, 1, 1)
                home.path("todayVerificationCount").asInt() shouldBe 1
            }

            test("일광 절약 시간이 시작되는 23시간짜리 하루도 회원 시간대의 자정으로 나눈다") {
                val userId = createUser(ZoneId.of("America/New_York"))
                val promiseId = createPromise(joinGroup(createGroup(), userId), LocalDate.of(2026, 3, 2), LocalDate.of(2026, 3, 15))

                // 뉴욕은 2026-03-08 일요일 02시에 한 시간을 건너뛴다. 그날은 UTC 05:00부터 다음 날 UTC 04:00 전까지다.
                clock.reset(Instant.parse("2026-03-09T03:59:59.999999Z"))
                createVerification(promiseId, Instant.parse("2026-03-08T04:59:59.999999Z"))
                createVerification(promiseId, Instant.parse("2026-03-08T05:00:00Z"))
                createVerification(promiseId)

                val sundayHome = home(userId)
                sundayHome.path("today").asString() shouldBe "2026-03-08"
                calendarDay(sundayHome, "2026-03-07") shouldBe listOf(1, 1, 1)
                calendarDay(sundayHome, "2026-03-08") shouldBe listOf(2, 1, 1)
                sundayHome.path("todayVerificationCount").asInt() shouldBe 2

                // 하루를 24시간으로 계산하면 한 시간 늦게 넘어간다. 실제 자정인 UTC 04:00에 다음 주 월요일이 된다.
                clock.advance(Duration.ofNanos(1_000))
                val mondayHome = home(userId)
                mondayHome.path("today").asString() shouldBe "2026-03-09"
                mondayHome.path("todayVerificationCount").asInt() shouldBe 0
            }

            test("일광 절약 시간이 끝나는 25시간짜리 하루도 회원 시간대의 자정으로 나눈다") {
                val userId = createUser(ZoneId.of("America/New_York"))
                val promiseId = createPromise(joinGroup(createGroup(), userId), LocalDate.of(2026, 10, 26), LocalDate.of(2026, 11, 8))

                // 뉴욕은 2026-11-01 일요일 01시대를 두 번 지난다. 그날은 UTC 04:00부터 다음 날 UTC 05:00 전까지다.
                clock.reset(Instant.parse("2026-11-02T04:59:59.999999Z"))
                createVerification(promiseId, Instant.parse("2026-11-01T03:59:59.999999Z"))
                createVerification(promiseId, Instant.parse("2026-11-01T04:00:00Z"))
                createVerification(promiseId)

                // 하루를 24시간으로 계산하면 마지막 한 시간의 인증이 월요일로 넘어간다.
                val sundayHome = home(userId)
                sundayHome.path("today").asString() shouldBe "2026-11-01"
                calendarDay(sundayHome, "2026-10-31") shouldBe listOf(1, 1, 1)
                calendarDay(sundayHome, "2026-11-01") shouldBe listOf(2, 1, 1)
                sundayHome.path("todayVerificationCount").asInt() shouldBe 2

                clock.advance(Duration.ofNanos(1_000))
                home(userId).path("today").asString() shouldBe "2026-11-02"
            }

            test("종료된 모임, 나간 모임, 삭제된 공약과 인증, 다른 회원의 공약은 모든 집계에서 뺀다") {
                val userId = createUser()
                val friendId = createUser()
                val groupId = createGroup()
                val groupMemberId = joinGroup(groupId, userId)
                val visiblePromise = createPromise(groupMemberId, monday, monday.plusDays(6))
                createVerification(visiblePromise)
                softDelete(Verification::class.java, createVerification(visiblePromise))

                // 아래 공약에는 모두 오늘 인증이 한 건씩 남아 있지만 홈에는 반영하지 않는다.
                val deletedPromise = createPromise(groupMemberId, monday, monday.plusDays(6))
                createVerification(deletedPromise)
                softDelete(Promise::class.java, deletedPromise)
                createVerification(createPromise(joinGroup(groupId, friendId), monday, monday.plusDays(6)))
                val endedGroupId = createGroup()
                createVerification(createPromise(joinGroup(endedGroupId, userId), monday, monday.plusDays(6)))
                endGroup(endedGroupId)
                val leftGroupMemberId = joinGroup(createGroup(), userId)
                createVerification(createPromise(leftGroupMemberId, monday, monday.plusDays(6)))
                softDelete(GroupMember::class.java, leftGroupMemberId)
                val deletedGroupId = createGroup()
                createVerification(createPromise(joinGroup(deletedGroupId, userId), monday, monday.plusDays(6)))
                softDelete(Group::class.java, deletedGroupId)

                // 남은 공약은 목표 7회 중 삭제하지 않은 인증 1회만 세어 14%다.
                val home = home(userId)
                val card = home.path("promises").single()
                card.path("promiseId").asString() shouldBe visiblePromise
                card.path("todayVerificationCount").asInt() shouldBe 1
                card.path("achievementRate").asInt() shouldBe 14
                home.path("todayVerificationCount").asInt() shouldBe 1
                home.path("weeklyAverageAchievementRate").asInt() shouldBe 14
                calendarDay(home, "2026-12-16") shouldBe listOf(1, 1, 1)
                calendarDay(home, "2026-12-17") shouldBe listOf(0, 0, 1)
            }

            test("회원이 시간대를 바꿔도 저장된 인증 날짜와 캘린더의 기록은 이동하지 않는다") {
                clock.reset(Instant.parse("2026-12-12T14:30:00Z"))
                val userId = createUser(seoul)
                val groupMemberId = joinGroup(createGroup(), userId)
                val promiseId = createPromise(groupMemberId, LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 20))
                createVerification(promiseId, Instant.parse("2026-12-11T16:00:00Z"))

                transaction.executeWithoutResult {
                    entityManager.find(User::class.java, userId).updateTimeZone(ZoneId.of("America/Los_Angeles"))
                }

                val response = home(userId)
                response.path("today").asString() shouldBe "2026-12-12"
                response.path("todayVerificationCount").asInt() shouldBe 1
                calendarDay(response, "2026-12-12") shouldBe listOf(1, 1, 1)
                calendarDay(response, "2026-12-11") shouldBe listOf(0, 0, 1)
            }

            test("온보딩을 마친 회원의 홈은 공약 수와 무관하게 SQL 세 번으로 읽는다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)
                repeat(10) {
                    createVerification(createPromise(groupMemberId, LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 20)))
                }
                transaction.executeWithoutResult { entityManager.find(User::class.java, userId).completeOnboarding() }

                val statistics = entityManager.entityManagerFactory.unwrap(SessionFactory::class.java).statistics
                statistics.isStatisticsEnabled = true
                statistics.clear()
                try {
                    home(userId).path("promises").size() shouldBe 10
                    statistics.prepareStatementCount shouldBe 3L
                } finally {
                    statistics.isStatisticsEnabled = false
                }
            }

            test("로그인하지 않았거나 토큰의 회원이 없으면 401로 응답한다") {
                getHome(null).status shouldBe 401

                val response = getHome("0000000000000")
                response.status shouldBe 401
                jsonMapper.readTree(response.contentAsByteArray).path("code").asString() shouldBe "UNAUTHORIZED"
            }
        }
    }

    private fun getHome(
        userId: String?,
    ): MockHttpServletResponse {
        val builder = get("/api/v1/home")
        if (userId != null) {
            builder.with(jwt().jwt { it.subject(userId) })
        }

        return mockMvc.perform(builder).andReturn().response
    }

    private fun home(
        userId: String,
    ): JsonNode {
        val response = getHome(userId)
        response.status shouldBe 200

        return jsonMapper.readTree(response.contentAsByteArray).path("data")
    }

    // 캘린더에서 해당 날짜의 인증 수, 인증한 공약 수, 그날이 기간에 드는 공약 수를 차례로 읽는다.
    private fun calendarDay(
        home: JsonNode,
        date: String,
    ): List<Int> {
        val day = home.path("calendar").single { it.path("date").asString() == date }

        return listOf("verificationCount", "verifiedPromiseCount", "ongoingPromiseCount").map { day.path(it).asInt() }
    }

    private fun createUser(
        timeZone: ZoneId? = null,
    ): String {
        return transaction.execute {
            val sequence = ++fixtureSequence
            val user = User(SocialProvider.KAKAO, "home-user-$sequence", "회원$sequence")
            timeZone?.let(user::updateTimeZone)
            entityManager.persist(user)

            user.id
        }
    }

    private fun createGroup(
        name: String = "책 읽는 모임",
    ): String {
        return transaction.execute {
            val group = Group.create(name, "HM%06d".format(++fixtureSequence), 10)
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
        weeklyTargetDays: Int = 7,
        dailyTargetCount: Int = 1,
    ): String {
        return transaction.execute {
            val promise = Promise.create(groupMemberId, "책 읽기", weeklyTargetDays, dailyTargetCount, startsOn, endsOn, startsOn)
            entityManager.persist(promise)

            promise.id
        }
    }

    private fun createVerification(
        promiseId: String,
        verifiedAt: Instant = clock.instant(),
    ): String {
        return transaction.execute {
            val recordedAt = verifiedAt
            val promise = entityManager.find(Promise::class.java, promiseId)
            val membership = entityManager.find(GroupMember::class.java, promise.groupMemberId)
            val owner = entityManager.find(User::class.java, membership.userId)
            val verificationDate = recordedAt.atZone(owner.timeZone ?: TimeZones.DEFAULT_USER_ZONE).toLocalDate()
            val verification = Verification.create(promiseId, "오늘도 책을 읽고 인증 기록을 남겼어요", recordedAt, verificationDate)
            entityManager.persist(verification)

            verification.id
        }
    }

    private fun softDelete(
        entityType: Class<*>,
        id: String,
    ) {
        transaction.executeWithoutResult { entityManager.remove(entityManager.find(entityType, id)) }
    }

    private fun noon(
        date: LocalDate,
    ): Instant {
        return date.atTime(12, 0).atZone(seoul).toInstant()
    }
}
