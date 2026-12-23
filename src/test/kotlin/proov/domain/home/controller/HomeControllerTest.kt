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
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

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

        context("GET /api/v1/home/today-verification") {
            test("모임과 공약이 없는 신규 회원은 오늘 날짜와 0을 받는다") {
                val response = todayVerification(createUser())

                response.properties().map { it.key }.toSet() shouldBe setOf("today", "verifiedPromiseCount")
                response.path("today").asString() shouldBe "2026-12-16"
                response.path("verifiedPromiseCount").asInt() shouldBe 0
            }

            test("오늘 한 번 이상 인증한 공약 수를 센다 (한 공약에 여러 번 인증해도 한 번으로 센다)") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)
                val twice = createPromise(groupMemberId, monday, monday.plusDays(6), dailyTargetCount = 2)
                val once = createPromise(groupMemberId, monday, monday.plusDays(6))
                val yesterdayOnly = createPromise(groupMemberId, monday, monday.plusDays(6))
                repeat(2) { createVerification(twice) }
                createVerification(once)
                createVerification(yesterdayOnly, noon(today.minusDays(1)))

                val response = todayVerification(userId)
                response.path("verifiedPromiseCount").asInt() shouldBe 2
            }

            test("오늘은 회원 시간대의 자정으로 나눈다") {
                val seoulUserId = createUser()
                val losAngelesUserId = createUser(ZoneId.of("America/Los_Angeles"))
                val seoulPromise = createPromise(joinGroup(createGroup(), seoulUserId), monday, monday.plusDays(6))
                val losAngelesPromise = createPromise(joinGroup(createGroup(), losAngelesUserId), monday, monday.plusDays(6))

                // 같은 시각이 서울에서는 수요일 정오이고 로스앤젤레스에서는 화요일 저녁이다.
                createVerification(seoulPromise)
                createVerification(losAngelesPromise)
                createVerification(losAngelesPromise, Instant.parse("2026-12-15T07:59:59.999999Z"))

                // 로스앤젤레스의 12-14 23:59는 어제이므로 오늘 인증한 공약은 하나뿐이다.
                val seoulResponse = todayVerification(seoulUserId)
                seoulResponse.path("today").asString() shouldBe "2026-12-16"
                seoulResponse.path("verifiedPromiseCount").asInt() shouldBe 1
                val losAngelesResponse = todayVerification(losAngelesUserId)
                losAngelesResponse.path("today").asString() shouldBe "2026-12-15"
                losAngelesResponse.path("verifiedPromiseCount").asInt() shouldBe 1
            }

            test("일광 절약 시간이 시작되는 23시간짜리 하루의 자정에 오늘이 바뀐다") {
                val userId = createUser(ZoneId.of("America/New_York"))
                val promiseId = createPromise(joinGroup(createGroup(), userId), LocalDate.of(2026, 3, 2), LocalDate.of(2026, 3, 15))

                // 뉴욕의 2026-03-08은 UTC 05:00부터 다음 날 UTC 04:00 전까지다.
                clock.reset(Instant.parse("2026-03-09T03:59:59.999999Z"))
                createVerification(promiseId, Instant.parse("2026-03-08T04:59:59.999999Z"))
                createVerification(promiseId, Instant.parse("2026-03-08T05:00:00Z"))
                createVerification(promiseId)

                todayVerification(userId).path("verifiedPromiseCount").asInt() shouldBe 1

                clock.advance(Duration.ofNanos(1_000))
                val afterMidnight = todayVerification(userId)
                afterMidnight.path("today").asString() shouldBe "2026-03-09"
            }

            test("종료된 모임, 나간 모임, 삭제된 공약과 인증, 다른 회원의 공약은 세지 않는다") {
                val userId = createUser()
                val friendId = createUser()
                val groupId = createGroup()
                val groupMemberId = joinGroup(groupId, userId)
                createVerification(createPromise(groupMemberId, monday, monday.plusDays(6)))
                val promiseWithDeletedVerification = createPromise(groupMemberId, monday, monday.plusDays(6))
                softDelete(Verification::class.java, createVerification(promiseWithDeletedVerification))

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

                val response = todayVerification(userId)
                response.path("verifiedPromiseCount").asInt() shouldBe 1
            }

            test("공약 수와 인증 수가 늘어도 SQL 두 번으로 읽는다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)
                repeat(10) { createVerification(createPromise(groupMemberId, monday, monday.plusDays(6))) }

                statementCount { todayVerification(userId).path("verifiedPromiseCount").asInt() shouldBe 10 } shouldBe 2L
            }

            test("로그인하지 않았거나 토큰의 회원이 없으면 401로 응답한다") {
                assertUnauthorized("/api/v1/home/today-verification")
            }
        }

        context("GET /api/v1/home/weekly-achievement") {
            test("공약이 없으면 이번 주 월요일과 일요일, 0을 받는다") {
                val response = weeklyAchievement(createUser())

                response.properties().map { it.key }.toSet() shouldBe setOf("weekStartsOn", "weekEndsOn", "promiseCount", "averageAchievementRate")
                response.path("weekStartsOn").asString() shouldBe "2026-12-14"
                response.path("weekEndsOn").asString() shouldBe "2026-12-20"
                response.path("promiseCount").asInt() shouldBe 0
                response.path("averageAchievementRate").asInt() shouldBe 0
            }

            test("그 주에 기간이 걸치는 공약의 달성률만 평균해 반올림한다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)

                // 지난주 일요일에 끝난 공약은 7일 모두 인증해 100%를 채웠어도, 다음 주 월요일에 시작하는 공약은 0%여도 평균에 넣지 않는다.
                val endedLastWeek = createPromise(groupMemberId, monday.minusDays(7), monday.minusDays(1))
                createDailyVerifications(endedLastWeek, monday.minusDays(7), 7)
                createPromise(groupMemberId, monday.plusDays(7), monday.plusDays(13))

                // 이번 주 월요일에 끝나는 공약은 지난주 화요일부터 금요일까지 하루 한 번씩 인증해 목표 7회 중 4회로 57%, 이번 주 일요일에 시작하는 공약은 0%다.
                val endsOnMonday = createPromise(groupMemberId, monday.minusDays(6), monday)
                createDailyVerifications(endsOnMonday, monday.minusDays(6), 4)
                createPromise(groupMemberId, monday.plusDays(6), monday.plusDays(12))

                // (57 + 0) / 2 = 28.5를 반올림한다.
                val response = weeklyAchievement(userId)
                response.path("promiseCount").asInt() shouldBe 2
                response.path("averageAchievementRate").asInt() shouldBe 29
            }

            test("달성률은 공약 전체 기간의 누적 인증으로 계산하고 목표를 넘겨도 100을 넘지 않는다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)

                // 주 3일 하루 2회로 2주를 진행하면 목표는 12회다. 지난주 월~수요일에 하루 1회씩 3회와 이번 주 월요일 2회를 합친 5회는 5 / 12로 42%다.
                val twoWeeks = createPromise(groupMemberId, monday.minusDays(7), monday.plusDays(6), weeklyTargetDays = 3, dailyTargetCount = 2)
                createDailyVerifications(twoWeeks, monday.minusDays(7), 3)
                repeat(2) { createVerification(twoWeeks, noon(monday)) }

                // 3일 동안 하루 1회가 목표인 공약은 매일 2회씩 6회를 인증해도 하루 목표 1회씩만 넣어 3 / 3으로 100%다.
                val overAchieved = createPromise(groupMemberId, monday, monday.plusDays(2))
                repeat(2) { createDailyVerifications(overAchieved, monday, 3) }

                // (42 + 100) / 2 = 71이다.
                weeklyAchievement(userId).path("averageAchievementRate").asInt() shouldBe 71
            }

            test("첫날 전체 목표만큼 인증해도 하루 목표 횟수까지만 달성률에 넣는다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)

                // 이번 주 월요일부터 4주 동안 주 3일, 하루 1회가 목표라 전체 목표는 3 × 4 = 12회다.
                // 첫날 12회를 인증해도 하루 목표 1회만 넣어 1 / 12를 반올림한 8%다. 상한이 없으면 100%가 된다.
                val promiseId = createPromise(groupMemberId, monday, monday.plusDays(27), weeklyTargetDays = 3)
                repeat(12) { createVerification(promiseId, noon(monday)) }

                weeklyAchievement(userId).path("averageAchievementRate").asInt() shouldBe 8
            }

            test("한 주는 월요일부터 일요일까지로 나누고 그 주 목표까지만 달성률에 넣는다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)

                // 지난주 수요일(12-09)부터 4주 동안 주 3일, 하루 1회 공약이다.
                // 수요일부터 5일이 걸친 첫 주와 이틀만 걸친 마지막 주를 포함해 목표는 3 + 3 + 3 + 3 + 2 = 14회다.
                val lastWednesday = monday.minusDays(5)
                val promiseId = createPromise(
                    groupMemberId,
                    lastWednesday,
                    lastWednesday.plusDays(27),
                    weeklyTargetDays = 3,
                )

                // 수요일부터 일요일까지 5일과 이번 주 월요일, 화요일에 인증하면 첫 주는 주간 목표 3회만, 이번 주는 2회를 넣어 5 / 14로 36%다.
                // 시작일부터 7일씩 묶으면 3 / 14로 21%, 일요일부터 한 주로 묶으면 6 / 14로 43%가 된다.
                createDailyVerifications(promiseId, lastWednesday, 7)

                weeklyAchievement(userId).path("averageAchievementRate").asInt() shouldBe 36
            }

            test("일요일에서 월요일로 넘어가는 회원 시간대의 자정에 이번 주가 바뀐다") {
                val userId = createUser()
                createPromise(joinGroup(createGroup(), userId), monday.minusDays(7), monday.plusDays(20))

                clock.reset(Instant.parse("2026-12-20T14:59:59.999999Z"))
                weeklyAchievement(userId).path("weekStartsOn").asString() shouldBe "2026-12-14"

                clock.advance(Duration.ofNanos(1_000))
                val newWeek = weeklyAchievement(userId)
                newWeek.path("weekStartsOn").asString() shouldBe "2026-12-21"
                newWeek.path("weekEndsOn").asString() shouldBe "2026-12-27"
            }

            test("같은 시각이라도 회원마다 자기 시간대의 이번 주를 받는다") {
                val seoulUserId = createUser()
                val losAngelesUserId = createUser(ZoneId.of("America/Los_Angeles"))

                // 서울은 일요일 23시 직후라 이미 다음 주 월요일이고 로스앤젤레스는 아직 일요일 아침이다.
                clock.reset(Instant.parse("2026-12-20T15:30:00Z"))
                weeklyAchievement(seoulUserId).path("weekStartsOn").asString() shouldBe "2026-12-21"
                weeklyAchievement(losAngelesUserId).path("weekStartsOn").asString() shouldBe "2026-12-14"
            }

            test("종료된 모임, 나간 모임, 삭제된 공약, 다른 회원의 공약은 평균에서 뺀다") {
                val userId = createUser()
                val friendId = createUser()
                val groupId = createGroup()
                val groupMemberId = joinGroup(groupId, userId)
                createVerification(createPromise(groupMemberId, monday, monday.plusDays(6)))

                val deletedPromise = createPromise(groupMemberId, monday, monday.plusDays(6))
                softDelete(Promise::class.java, deletedPromise)
                createPromise(joinGroup(groupId, friendId), monday, monday.plusDays(6))
                val endedGroupId = createGroup()
                createPromise(joinGroup(endedGroupId, userId), monday, monday.plusDays(6))
                endGroup(endedGroupId)
                val leftGroupMemberId = joinGroup(createGroup(), userId)
                createPromise(leftGroupMemberId, monday, monday.plusDays(6))
                softDelete(GroupMember::class.java, leftGroupMemberId)
                val deletedGroupId = createGroup()
                createPromise(joinGroup(deletedGroupId, userId), monday, monday.plusDays(6))
                softDelete(Group::class.java, deletedGroupId)

                // 남은 공약은 목표 7회 중 1회라 14%다.
                val response = weeklyAchievement(userId)
                response.path("promiseCount").asInt() shouldBe 1
                response.path("averageAchievementRate").asInt() shouldBe 14
            }

            test("공약 수와 상관없이 SQL 세 번으로 읽고 공약이 없으면 날짜별 인증 수를 읽지 않는다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)
                repeat(10) { createVerification(createPromise(groupMemberId, monday, monday.plusDays(6))) }

                // 회원, 공약, 달성률 상한에 쓰는 날짜별 인증 수를 한 번씩 읽는다.
                statementCount { weeklyAchievement(userId).path("promiseCount").asInt() shouldBe 10 } shouldBe 3L

                // 공약이 없으면 회원과 공약만 읽는다.
                val userWithoutPromiseId = createUser()
                statementCount {
                    weeklyAchievement(userWithoutPromiseId).path("promiseCount").asInt() shouldBe 0
                } shouldBe 2L
            }

            test("로그인하지 않았거나 토큰의 회원이 없으면 401로 응답한다") {
                assertUnauthorized("/api/v1/home/weekly-achievement")
            }
        }

        context("GET /api/v1/home/promises") {
            test("모임과 공약이 없는 신규 회원은 조회한 기간과 빈 목록을 받는다") {
                val response = promises(createUser(), "2026-12-16", "2026-12-16")

                response.properties().map { it.key }.toSet() shouldBe setOf("startDate", "endDate", "days", "promises")
                response.path("startDate").asString() shouldBe "2026-12-16"
                response.path("endDate").asString() shouldBe "2026-12-16"
                response.path("promises").isEmpty shouldBe true
                response.path("days").single().properties().map { it.key }.toSet() shouldBe setOf("date", "verificationCount")
                dayCounts(response) shouldBe mapOf("2026-12-16" to 0)
            }

            test("날짜마다 모든 공약에 그날 올린 인증 수를 합쳐 센다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)
                val twiceADay = createPromise(groupMemberId, monday, monday.plusDays(6), dailyTargetCount = 2)
                val tuesdayToThursday = createPromise(groupMemberId, monday.plusDays(1), monday.plusDays(3))

                // 월요일은 한 번, 화요일은 두 공약에 두 번과 한 번, 수요일은 하루 1회 목표를 넘겨 세 번 인증한다.
                createVerification(twiceADay, noon(monday))
                repeat(2) { createVerification(twiceADay, noon(monday.plusDays(1))) }
                createVerification(tuesdayToThursday, noon(monday.plusDays(1)))
                repeat(3) { createVerification(tuesdayToThursday) }

                // 공약 시작 전인 일요일과 인증이 없는 목요일, 금요일도 빠지지 않는다.
                val response = promises(userId, "2026-12-13", "2026-12-18")
                response.path("days").values().map { it.path("date").asString() } shouldBe listOf("2026-12-13", "2026-12-14", "2026-12-15", "2026-12-16", "2026-12-17", "2026-12-18")
                dayCounts(response) shouldBe mapOf(
                    "2026-12-13" to 0,
                    "2026-12-14" to 1,
                    "2026-12-15" to 3,
                    "2026-12-16" to 3,
                    "2026-12-17" to 0,
                    "2026-12-18" to 0,
                )
            }

            test("날짜별 인증 수는 달이 바뀌는 31일 기간도 하루도 빠뜨리지 않는다") {
                val days = promises(createUser(), "2026-12-15", "2027-01-14").path("days").values().map { it.path("date").asString() }

                days shouldBe (0L..30L).map { LocalDate.of(2026, 12, 15).plusDays(it).toString() }
            }

            test("조회 기간에 기간이 걸치는 공약을 모두 담고 시작일과 종료일 당일도 포함한다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)
                createPromise(groupMemberId, today.minusDays(3), today.minusDays(1))
                createPromise(groupMemberId, today.plusDays(1), today.plusDays(3))
                val endsToday = createPromise(groupMemberId, today.minusDays(2), today)
                val startsToday = createPromise(groupMemberId, today, today.plusDays(2))

                promises(userId, "2026-12-16", "2026-12-16").path("promises").values().map { it.path("promiseId").asString() } shouldBe listOf(startsToday, endsToday)
            }

            test("공약을 만든 순서의 내림차순으로 정렬하고 모임 참가 순서는 쓰지 않는다") {
                val userId = createUser()
                val earlierGroupMemberId = joinGroup(createGroup("먼저 참여한 모임"), userId)
                val laterGroupMemberId = joinGroup(createGroup("나중에 참여한 모임"), userId)

                // 먼저 참여한 모임의 공약을 가운데에 만들어 모임 순서와 만든 순서가 다르게 한다.
                val first = createPromise(laterGroupMemberId, monday, monday.plusDays(6))
                val second = createPromise(earlierGroupMemberId, monday, monday.plusDays(6))
                val third = createPromise(laterGroupMemberId, monday, monday.plusDays(6))
                val fourth = createPromise(earlierGroupMemberId, monday, monday.plusDays(6))

                val cards = promises(userId, "2026-12-16", "2026-12-16").path("promises").values()
                cards.map { it.path("promiseId").asString() } shouldBe listOf(fourth, third, second, first)
                cards.map { it.path("groupName").asString() } shouldBe listOf("먼저 참여한 모임", "나중에 참여한 모임", "먼저 참여한 모임", "나중에 참여한 모임")
            }

            test("하루를 조회하면 그날 인증 수가 하루 목표에 못 미치면 인증 전이고 목표를 채우면 완료다") {
                val userId = createUser()
                val groupId = createGroup("아침 모임")
                val promiseId = createPromise(joinGroup(groupId, userId), monday, monday.plusDays(6), dailyTargetCount = 2)
                createVerification(promiseId, noon(today.minusDays(1)))
                createVerification(promiseId)

                // 하루 두 번이 목표인 공약에 오늘 한 번만 인증하면 아직 인증 전이다. 어제 인증은 오늘 인증 수에 넣지 않는다.
                val pendingCard = promises(userId, "2026-12-16", "2026-12-16").path("promises").single()
                pendingCard.properties().map { it.key }.toSet() shouldBe setOf(
                    "promiseId", "promiseTitle", "groupId", "groupName", "weeklyTargetDays", "dailyTargetCount", "verificationCount", "targetCount", "achievementRate", "isCompleted",
                )
                pendingCard.path("promiseId").asString() shouldBe promiseId
                pendingCard.path("promiseTitle").asString() shouldBe "책 읽기"
                pendingCard.path("groupId").asString() shouldBe groupId
                pendingCard.path("groupName").asString() shouldBe "아침 모임"
                pendingCard.path("weeklyTargetDays").asInt() shouldBe 7
                pendingCard.path("dailyTargetCount").asInt() shouldBe 2
                pendingCard.path("verificationCount").asInt() shouldBe 1
                pendingCard.path("targetCount").asInt() shouldBe 2
                pendingCard.path("isCompleted").asBoolean() shouldBe false

                // 두 번째 인증으로 하루 목표를 채우면 완료가 되고, 목표보다 많이 인증해도 완료를 유지한다.
                createVerification(promiseId)
                promises(userId, "2026-12-16", "2026-12-16").path("promises").single().path("isCompleted").asBoolean() shouldBe true
                createVerification(promiseId)
                val completedCard = promises(userId, "2026-12-16", "2026-12-16").path("promises").single()
                completedCard.path("verificationCount").asInt() shouldBe 3
                completedCard.path("isCompleted").asBoolean() shouldBe true
            }

            test("여러 날을 조회하면 공약 기간과 겹치는 날의 목표를 합쳐 완료를 판정한다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)

                // 월요일부터 수요일까지 공약이고 하루 한 번이 목표다. 월~금을 조회해도 겹치는 3일이 목표다.
                val promiseId = createPromise(groupMemberId, monday, monday.plusDays(2))
                createVerification(promiseId, noon(monday))
                createVerification(promiseId, noon(monday.plusDays(1)))

                val pending = promises(userId, "2026-12-14", "2026-12-18").path("promises").single()
                pending.path("verificationCount").asInt() shouldBe 2
                pending.path("targetCount").asInt() shouldBe 3
                pending.path("isCompleted").asBoolean() shouldBe false

                createVerification(promiseId)
                val completed = promises(userId, "2026-12-14", "2026-12-18").path("promises").single()
                completed.path("verificationCount").asInt() shouldBe 3
                completed.path("isCompleted").asBoolean() shouldBe true
            }

            test("달성률은 조회 기간과 상관없이 공약 전체 기간의 누적 인증으로 계산하고 목표를 넘겨도 100을 넘지 않는다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)

                // 주 3일 하루 2회로 2주를 진행하면 목표는 12회다. 지난주 월~수요일에 하루 1회씩 3회와 이번 주 월요일 2회를 합친 5회는 5 / 12로 42%다.
                val twoWeeks = createPromise(groupMemberId, monday.minusDays(7), monday.plusDays(6), weeklyTargetDays = 3, dailyTargetCount = 2)
                createDailyVerifications(twoWeeks, monday.minusDays(7), 3)
                repeat(2) { createVerification(twoWeeks, noon(monday)) }

                // 3일 동안 하루 1회가 목표인 공약은 매일 2회씩 6회를 인증해도 하루 목표 1회씩만 넣어 3 / 3으로 100%다.
                val overAchieved = createPromise(groupMemberId, monday, monday.plusDays(2))
                repeat(2) { createDailyVerifications(overAchieved, monday, 3) }

                val achievementRates = promises(userId, "2026-12-16", "2026-12-16").path("promises").values().associate { it.path("promiseId").asString() to it.path("achievementRate").asInt() }
                achievementRates shouldBe mapOf(twoWeeks to 42, overAchieved to 100)
            }

            test("카드의 인증 수와 완료 여부는 그날 인증을 모두 세고 달성률에는 하루 목표 횟수까지만 넣는다") {
                val userId = createUser()
                val promiseId = createPromise(joinGroup(createGroup(), userId), monday, monday.plusDays(6))
                repeat(3) { createVerification(promiseId) }

                // 하루 1회 목표에 오늘 3회 인증하면 카드에는 3회를 그대로 보여 주고 완료다.
                // 달성률은 오늘 1회만 넣어 목표 7회 중 1회, 1 / 7을 반올림한 14%다. 상한이 없으면 3 / 7로 43%가 된다.
                val card = promises(userId, "2026-12-16", "2026-12-16").path("promises").single()
                card.path("verificationCount").asInt() shouldBe 3
                card.path("targetCount").asInt() shouldBe 1
                card.path("isCompleted").asBoolean() shouldBe true
                card.path("achievementRate").asInt() shouldBe 14
            }

            test("인증은 회원 시간대의 자정으로 나눈 저장된 날짜로 센다") {
                val userId = createUser(ZoneId.of("America/Los_Angeles"))
                val promiseId = createPromise(joinGroup(createGroup(), userId), monday, monday.plusDays(6))
                createVerification(promiseId, Instant.parse("2026-12-15T07:59:59.999999Z"))
                createVerification(promiseId, Instant.parse("2026-12-15T08:00:00Z"))

                promises(userId, "2026-12-14", "2026-12-14").path("promises").single().path("verificationCount").asInt() shouldBe 1
                promises(userId, "2026-12-15", "2026-12-15").path("promises").single().path("verificationCount").asInt() shouldBe 1
                dayCounts(promises(userId, "2026-12-14", "2026-12-15")) shouldBe mapOf("2026-12-14" to 1, "2026-12-15" to 1)
            }

            test("종료된 모임, 나간 모임, 삭제된 공약과 인증, 다른 회원의 공약은 뺀다") {
                val userId = createUser()
                val friendId = createUser()
                val groupId = createGroup()
                val groupMemberId = joinGroup(groupId, userId)
                val visiblePromise = createPromise(groupMemberId, monday, monday.plusDays(6))
                createVerification(visiblePromise)

                // 삭제할 인증은 어제 날짜로 만든다. 오늘 인증과 같은 날이면 하루 목표 1회 상한에 가려 달성률에서 빠졌는지 알 수 없다.
                val deletedVerification = createVerification(visiblePromise, noon(today.minusDays(1)))
                softDelete(Verification::class.java, deletedVerification)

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

                // 어제와 오늘을 조회한다. 남은 공약은 삭제하지 않은 인증 1회만 세어 인증 수가 1이고 목표 7회 중 1회라 1 / 7로 14%다.
                // 삭제한 인증까지 세면 인증 수는 2, 달성률은 2 / 7로 29%가 된다.
                val response = promises(userId, "2026-12-15", "2026-12-16")
                dayCounts(response) shouldBe mapOf("2026-12-15" to 0, "2026-12-16" to 1)
                val card = response.path("promises").single()
                card.path("promiseId").asString() shouldBe visiblePromise
                card.path("verificationCount").asInt() shouldBe 1
                card.path("achievementRate").asInt() shouldBe 14
            }

            test("공약 수와 무관하게 SQL 네 번으로 읽는다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)
                repeat(10) { createVerification(createPromise(groupMemberId, LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 20))) }

                // 회원, 공약, 달성률 상한에 쓰는 날짜별 인증 수, 조회 기간의 인증 날짜를 한 번씩 읽는다.
                statementCount { promises(userId, "2026-12-14", "2026-12-20").path("promises").size() shouldBe 10 } shouldBe 4L
            }

            test("기간이 31일을 넘거나 종료일이 시작일보다 빠르거나 날짜가 없거나 형식이 틀리면 400으로 응답한다") {
                val userId = createUser()
                val invalidQueries = listOf(
                    "startDate=2026-12-01&endDate=2027-01-01",
                    "startDate=2026-12-16&endDate=2026-12-15",
                    "startDate=2026-12-01",
                    "",
                    "startDate=2026-12-01&endDate=tomorrow",
                )

                for (query in invalidQueries) {
                    val response = request("/api/v1/home/promises?$query", userId)
                    response.status shouldBe 400
                    jsonMapper.readTree(response.contentAsByteArray).path("code").asString() shouldBe "INVALID_INPUT"
                }
            }

            test("로그인하지 않았거나 토큰의 회원이 없으면 401로 응답한다") {
                assertUnauthorized("/api/v1/home/promises?startDate=2026-12-16&endDate=2026-12-16")
            }
        }
    }

    private fun promises(
        userId: String,
        startDate: String,
        endDate: String,
    ): JsonNode {
        return data("/api/v1/home/promises?startDate=$startDate&endDate=$endDate", userId)
    }

    // 날짜마다 인증 수를 꺼낸다.
    private fun dayCounts(
        response: JsonNode,
    ): Map<String, Int> {
        return response.path("days").values().associate { it.path("date").asString() to it.path("verificationCount").asInt() }
    }

    private fun assertUnauthorized(
        path: String,
    ) {
        request(path, null).status shouldBe 401

        val response = request(path, "0000000000000")
        response.status shouldBe 401
        jsonMapper.readTree(response.contentAsByteArray).path("code").asString() shouldBe "UNAUTHORIZED"
    }

    private fun request(
        path: String,
        userId: String?,
    ): MockHttpServletResponse {
        val builder = get(path)
        if (userId != null) {
            builder.with(jwt().jwt { it.subject(userId) })
        }

        return mockMvc.perform(builder).andReturn().response
    }

    private fun data(
        path: String,
        userId: String,
    ): JsonNode {
        val response = request(path, userId)
        response.status shouldBe 200

        return jsonMapper.readTree(response.contentAsByteArray).path("data")
    }

    private fun todayVerification(
        userId: String,
    ): JsonNode {
        return data("/api/v1/home/today-verification", userId)
    }

    private fun weeklyAchievement(
        userId: String,
    ): JsonNode {
        return data("/api/v1/home/weekly-achievement", userId)
    }

    private fun statementCount(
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
            val promise = entityManager.find(Promise::class.java, promiseId)
            val membership = entityManager.find(GroupMember::class.java, promise.groupMemberId)
            val owner = entityManager.find(User::class.java, membership.userId)
            val verification = Verification.create(promiseId, "오늘도 책을 읽고 인증 기록을 남겼어요", verifiedAt, owner.todayAt(verifiedAt))
            entityManager.persist(verification)

            verification.id
        }
    }

    // 첫날부터 하루에 한 번씩 이어서 인증한다. 같은 날 인증은 하루 목표까지만 달성률에 넣으므로 진행을 쌓을 때는 날짜를 나눈다.
    private fun createDailyVerifications(
        promiseId: String,
        firstDay: LocalDate,
        days: Int,
    ) {
        repeat(days) { day ->
            val verifiedAt = noon(firstDay.plusDays(day.toLong()))
            createVerification(promiseId, verifiedAt)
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
