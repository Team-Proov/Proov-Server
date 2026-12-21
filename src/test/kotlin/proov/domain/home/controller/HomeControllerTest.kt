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

        context("GET /api/v1/home/today-verification") {
            test("모임과 공약이 없는 신규 회원은 오늘 날짜와 0을 받는다") {
                val response = todayVerification(createUser())

                response.properties().map { it.key }.toSet() shouldBe setOf("today", "verifiedPromiseCount", "verificationCount")
                response.path("today").asString() shouldBe "2026-12-16"
                response.path("verifiedPromiseCount").asInt() shouldBe 0
                response.path("verificationCount").asInt() shouldBe 0
            }

            test("오늘 한 번 이상 인증한 공약 수와 올린 인증 수를 따로 센다") {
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
                response.path("verificationCount").asInt() shouldBe 3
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

                val seoulResponse = todayVerification(seoulUserId)
                seoulResponse.path("today").asString() shouldBe "2026-12-16"
                seoulResponse.path("verificationCount").asInt() shouldBe 1
                val losAngelesResponse = todayVerification(losAngelesUserId)
                losAngelesResponse.path("today").asString() shouldBe "2026-12-15"
                losAngelesResponse.path("verificationCount").asInt() shouldBe 1
            }

            test("일광 절약 시간이 시작되는 23시간짜리 하루의 자정에 오늘이 바뀐다") {
                val userId = createUser(ZoneId.of("America/New_York"))
                val promiseId = createPromise(joinGroup(createGroup(), userId), LocalDate.of(2026, 3, 2), LocalDate.of(2026, 3, 15))

                // 뉴욕의 2026-03-08은 UTC 05:00부터 다음 날 UTC 04:00 전까지다.
                clock.reset(Instant.parse("2026-03-09T03:59:59.999999Z"))
                createVerification(promiseId, Instant.parse("2026-03-08T04:59:59.999999Z"))
                createVerification(promiseId, Instant.parse("2026-03-08T05:00:00Z"))
                createVerification(promiseId)

                todayVerification(userId).path("verificationCount").asInt() shouldBe 2

                clock.advance(Duration.ofNanos(1_000))
                val monday = todayVerification(userId)
                monday.path("today").asString() shouldBe "2026-03-09"
                monday.path("verificationCount").asInt() shouldBe 0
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
                response.path("verificationCount").asInt() shouldBe 1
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

                // 지난주 일요일에 끝난 공약은 100%를 채웠어도, 다음 주 월요일에 시작하는 공약은 0%여도 평균에 넣지 않는다.
                val endedLastWeek = createPromise(groupMemberId, monday.minusDays(7), monday.minusDays(1))
                repeat(7) { createVerification(endedLastWeek, noon(monday.minusDays(4))) }
                createPromise(groupMemberId, monday.plusDays(7), monday.plusDays(13))

                // 이번 주 월요일에 끝나는 공약은 목표 7회 중 4회로 57%, 이번 주 일요일에 시작하는 공약은 0%다.
                val endsOnMonday = createPromise(groupMemberId, monday.minusDays(6), monday)
                repeat(4) { createVerification(endsOnMonday, noon(monday.minusDays(4))) }
                createPromise(groupMemberId, monday.plusDays(6), monday.plusDays(12))

                // (57 + 0) / 2 = 28.5를 반올림한다.
                val response = weeklyAchievement(userId)
                response.path("promiseCount").asInt() shouldBe 2
                response.path("averageAchievementRate").asInt() shouldBe 29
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

                // 42%와 100%의 평균이다.
                weeklyAchievement(userId).path("averageAchievementRate").asInt() shouldBe 71
            }

            test("date를 보내면 그 날짜가 속한 월요일부터 일요일까지의 공약으로 계산한다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)
                createPromise(groupMemberId, monday.minusDays(7), monday.minusDays(1))
                createPromise(groupMemberId, monday, monday.plusDays(6))

                // 지난주 일요일을 보내면 지난주 월요일부터 그 일요일까지가 한 주다.
                val lastWeek = weeklyAchievement(userId, "2026-12-13")
                lastWeek.path("weekStartsOn").asString() shouldBe "2026-12-07"
                lastWeek.path("weekEndsOn").asString() shouldBe "2026-12-13"
                lastWeek.path("promiseCount").asInt() shouldBe 1

                weeklyAchievement(userId, "2026-12-14").path("promiseCount").asInt() shouldBe 1
                weeklyAchievement(userId, "2026-12-20").path("weekStartsOn").asString() shouldBe "2026-12-14"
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

            test("공약 수와 상관없이 date 유무에 따라 SQL 두 번으로 읽는다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)
                repeat(10) { createVerification(createPromise(groupMemberId, monday, monday.plusDays(6))) }

                statementCount { weeklyAchievement(userId).path("promiseCount").asInt() shouldBe 10 } shouldBe 2L
                statementCount { weeklyAchievement(userId, "2026-12-16").path("promiseCount").asInt() shouldBe 10 } shouldBe 2L
            }

            test("date가 날짜 형식이 아니면 400으로 응답한다") {
                val response = request("/api/v1/home/weekly-achievement?date=2026-13-40", createUser())

                response.status shouldBe 400
                jsonMapper.readTree(response.contentAsByteArray).path("code").asString() shouldBe "INVALID_INPUT"
            }

            test("로그인하지 않았거나 토큰의 회원이 없으면 401로 응답한다") {
                assertUnauthorized("/api/v1/home/weekly-achievement")
                assertUnauthorized("/api/v1/home/weekly-achievement?date=2026-12-14")
            }
        }

        context("GET /api/v1/home/calendar") {
            test("기간의 날짜를 하루도 빠뜨리지 않고 날짜순으로 반환한다") {
                val response = calendar(createUser(), "2026-12-30", "2027-01-02")

                response.properties().map { it.key }.toSet() shouldBe setOf("startDate", "endDate", "days")
                response.path("days").values().map { it.path("date").asString() } shouldBe listOf("2026-12-30", "2026-12-31", "2027-01-01", "2027-01-02")
                for (day in response.path("days").values()) {
                    day.properties().map { it.key }.toSet() shouldBe setOf("date", "totalPromiseCount", "pendingPromiseCount", "completedPromiseCount")
                    calendarDay(response, day.path("date").asString()) shouldBe listOf(0, 0, 0)
                }
            }

            test("날짜마다 그날 기간에 드는 공약 수와 인증 전, 완료 수를 센다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)

                // 수요일에 끝나는 공약은 하루 2회, 수요일에 시작하는 공약은 하루 1회가 목표다.
                val endsOnWednesday = createPromise(groupMemberId, today.minusDays(6), today, dailyTargetCount = 2)
                val startsOnWednesday = createPromise(groupMemberId, today, today.plusDays(6))
                createVerification(endsOnWednesday, noon(monday))
                createVerification(endsOnWednesday, noon(monday.plusDays(1)))
                repeat(2) { createVerification(endsOnWednesday, noon(monday.plusDays(1))) }
                createVerification(endsOnWednesday)
                createVerification(startsOnWednesday)

                val response = calendar(userId, "2026-12-14", "2026-12-20")
                // 월요일은 하루 2회 중 1회라 인증 전, 화요일은 2회를 채워 완료다.
                calendarDay(response, "2026-12-14") shouldBe listOf(1, 1, 0)
                calendarDay(response, "2026-12-15") shouldBe listOf(1, 0, 1)
                // 수요일은 끝나는 공약이 1회로 인증 전이고 시작하는 공약은 완료다.
                calendarDay(response, "2026-12-16") shouldBe listOf(2, 1, 1)
                for (date in listOf("2026-12-17", "2026-12-18", "2026-12-19", "2026-12-20")) {
                    calendarDay(response, date) shouldBe listOf(1, 1, 0)
                }
            }

            test("조회 기간에 걸치지 않는 공약과 기간 밖의 인증은 반영하지 않는다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)
                val promiseId = createPromise(groupMemberId, monday.minusDays(7), monday.plusDays(13))
                createVerification(promiseId, noon(monday.minusDays(1)))
                createPromise(groupMemberId, monday.minusDays(20), monday.minusDays(14))

                val response = calendar(userId, "2026-12-14", "2026-12-15")
                calendarDay(response, "2026-12-14") shouldBe listOf(1, 1, 0)
                calendarDay(response, "2026-12-15") shouldBe listOf(1, 1, 0)
                response.path("days").size() shouldBe 2
            }

            test("인증 날짜는 회원 시간대의 자정으로 나눈 저장된 날짜를 쓴다") {
                val userId = createUser()
                val promiseId = createPromise(joinGroup(createGroup(), userId), monday, monday.plusDays(6))

                // UTC 14:59:59.999999는 서울의 화요일 마지막 순간이고 UTC 15:00:00은 수요일 0시다.
                createVerification(promiseId, Instant.parse("2026-12-15T14:59:59.999999Z"))
                createVerification(promiseId, Instant.parse("2026-12-15T15:00:00Z"))

                val response = calendar(userId, "2026-12-14", "2026-12-17")
                calendarDay(response, "2026-12-15") shouldBe listOf(1, 0, 1)
                calendarDay(response, "2026-12-16") shouldBe listOf(1, 0, 1)
                calendarDay(response, "2026-12-17") shouldBe listOf(1, 1, 0)
            }

            test("회원이 시간대를 바꿔도 저장된 인증 날짜는 이동하지 않는다") {
                clock.reset(Instant.parse("2026-12-12T14:30:00Z"))
                val userId = createUser(seoul)
                val promiseId = createPromise(joinGroup(createGroup(), userId), LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 20))
                createVerification(promiseId, Instant.parse("2026-12-11T16:00:00Z"))

                transaction.executeWithoutResult {
                    entityManager.find(User::class.java, userId).updateTimeZone(ZoneId.of("America/Los_Angeles"))
                }

                // 서울 기준 12-12 0시 1분에 올린 인증은 로스앤젤레스로 옮겨도 12-12에 남는다.
                calendarDay(calendar(userId, "2026-12-11", "2026-12-12"), "2026-12-12") shouldBe listOf(1, 0, 1)
            }

            test("종료된 모임, 나간 모임, 삭제된 공약과 인증, 다른 회원의 공약은 모든 집계에서 뺀다") {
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

                // 남은 공약은 둘이며 하나만 오늘 인증했다.
                calendarDay(calendar(userId, "2026-12-16", "2026-12-16"), "2026-12-16") shouldBe listOf(2, 1, 1)
            }

            test("기간은 시작일과 종료일을 포함해 31일까지 조회한다") {
                val userId = createUser()

                val response = calendar(userId, "2026-12-01", "2026-12-31")
                response.path("days").size() shouldBe 31
                response.path("days").first().path("date").asString() shouldBe "2026-12-01"
                response.path("days").last().path("date").asString() shouldBe "2026-12-31"
                calendar(userId, "2026-12-16", "2026-12-16").path("days").size() shouldBe 1
            }

            test("기간이 31일을 넘거나 종료일이 시작일보다 빠르거나 날짜가 없거나 형식이 틀리면 400으로 응답한다") {
                val userId = createUser()
                val invalidQueries = listOf(
                    "startDate=2026-12-01&endDate=2027-01-01",
                    "startDate=2026-12-16&endDate=2026-12-15",
                    "startDate=2026-12-01",
                    "endDate=2026-12-01",
                    "",
                    "startDate=2026-12-01&endDate=tomorrow",
                    "startDate=1000-01-01&endDate=9999-12-31",
                )

                for (query in invalidQueries) {
                    val response = request("/api/v1/home/calendar?$query", userId)
                    response.status shouldBe 400
                    jsonMapper.readTree(response.contentAsByteArray).path("code").asString() shouldBe "INVALID_INPUT"
                }
            }

            test("공약과 인증이 늘어도 SQL 세 번으로 읽는다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)
                repeat(10) { createVerification(createPromise(groupMemberId, LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 20))) }

                statementCount { calendar(userId, "2026-12-14", "2026-12-20").path("days").size() shouldBe 7 } shouldBe 3L
            }

            test("로그인하지 않았거나 토큰의 회원이 없으면 401로 응답한다") {
                assertUnauthorized("/api/v1/home/calendar?startDate=2026-12-14&endDate=2026-12-20")
            }
        }

        context("GET /api/v1/home/promises") {
            test("모임과 공약이 없는 신규 회원은 조회한 기간과 빈 목록을 받는다") {
                val response = promises(createUser(), "2026-12-16", "2026-12-16")

                response.properties().map { it.key }.toSet() shouldBe setOf("startDate", "endDate", "promises")
                response.path("startDate").asString() shouldBe "2026-12-16"
                response.path("endDate").asString() shouldBe "2026-12-16"
                response.path("promises").isEmpty shouldBe true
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

                // 주 3일 하루 2회로 2주를 진행하면 목표는 12회다. 지난주 3회와 이번 주 2회를 합친 5회는 42%다.
                val twoWeeks = createPromise(groupMemberId, monday.minusDays(7), monday.plusDays(6), weeklyTargetDays = 3, dailyTargetCount = 2)
                repeat(3) { createVerification(twoWeeks, noon(monday.minusDays(5))) }
                repeat(2) { createVerification(twoWeeks, noon(monday)) }
                val overAchieved = createPromise(groupMemberId, monday, monday.plusDays(2))
                repeat(4) { createVerification(overAchieved, noon(monday)) }

                val achievementRates = promises(userId, "2026-12-16", "2026-12-16").path("promises").values().associate { it.path("promiseId").asString() to it.path("achievementRate").asInt() }
                achievementRates shouldBe mapOf(twoWeeks to 42, overAchieved to 100)
            }

            test("인증은 회원 시간대의 자정으로 나눈 저장된 날짜로 센다") {
                val userId = createUser(ZoneId.of("America/Los_Angeles"))
                val promiseId = createPromise(joinGroup(createGroup(), userId), monday, monday.plusDays(6))
                createVerification(promiseId, Instant.parse("2026-12-15T07:59:59.999999Z"))
                createVerification(promiseId, Instant.parse("2026-12-15T08:00:00Z"))

                promises(userId, "2026-12-14", "2026-12-14").path("promises").single().path("verificationCount").asInt() shouldBe 1
                promises(userId, "2026-12-15", "2026-12-15").path("promises").single().path("verificationCount").asInt() shouldBe 1
            }

            test("종료된 모임, 나간 모임, 삭제된 공약과 인증, 다른 회원의 공약은 뺀다") {
                val userId = createUser()
                val friendId = createUser()
                val groupId = createGroup()
                val groupMemberId = joinGroup(groupId, userId)
                val visiblePromise = createPromise(groupMemberId, monday, monday.plusDays(6))
                createVerification(visiblePromise)
                softDelete(Verification::class.java, createVerification(visiblePromise))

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
                val card = promises(userId, "2026-12-16", "2026-12-16").path("promises").single()
                card.path("promiseId").asString() shouldBe visiblePromise
                card.path("verificationCount").asInt() shouldBe 1
                card.path("achievementRate").asInt() shouldBe 14
            }

            test("공약 수와 무관하게 SQL 세 번으로 읽는다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)
                repeat(10) { createVerification(createPromise(groupMemberId, LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 20))) }

                statementCount { promises(userId, "2026-12-14", "2026-12-20").path("promises").size() shouldBe 10 } shouldBe 3L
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
        date: String? = null,
    ): JsonNode {
        return data("/api/v1/home/weekly-achievement" + (date?.let { "?date=$it" } ?: ""), userId)
    }

    private fun calendar(
        userId: String,
        startDate: String,
        endDate: String,
    ): JsonNode {
        return data("/api/v1/home/calendar?startDate=$startDate&endDate=$endDate", userId)
    }

    // 캘린더에서 해당 날짜의 전체, 인증 전, 완료 공약 수를 차례로 읽는다.
    private fun calendarDay(
        calendar: JsonNode,
        date: String,
    ): List<Int> {
        val day = calendar.path("days").single { it.path("date").asString() == date }

        return listOf("totalPromiseCount", "pendingPromiseCount", "completedPromiseCount").map { day.path(it).asInt() }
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
            val recordedAt = verifiedAt
            val promise = entityManager.find(Promise::class.java, promiseId)
            val membership = entityManager.find(GroupMember::class.java, promise.groupMemberId)
            val owner = entityManager.find(User::class.java, membership.userId)
            val authorLocalDate = recordedAt.atZone(owner.timeZone ?: TimeZones.DEFAULT_USER_ZONE).toLocalDate()
            val verification = Verification.create(promiseId, "오늘도 책을 읽고 인증 기록을 남겼어요", recordedAt, authorLocalDate)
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
