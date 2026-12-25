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
import proov.domain.verification.entity.Verification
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
                val response = getTodayVerification(createUser())

                response.properties().map { it.key }.toSet() shouldBe setOf("today", "verifiedPromiseCount")
                response.path("today").asString() shouldBe "2026-12-16"
                response.path("verifiedPromiseCount").asInt() shouldBe 0
            }

            test("하루 세 번이 목표인 공약은 오늘 세 번을 모두 인증했을 때 한 개로 센다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)
                val threeTimesPromise = createPromise(groupMemberId, monday, monday.plusDays(6), dailyTargetCount = 3)

                // 어제 채운 목표는 오늘 개수에 넣지 않는다.
                repeat(3) { createVerification(threeTimesPromise, noon(today.minusDays(1))) }
                getTodayVerification(userId).path("verifiedPromiseCount").asInt() shouldBe 0

                // 세 번째 인증에 한 개가 되고, 목표를 넘겨 인증해도 한 개로 남는다.
                for (expectedCount in listOf(0, 0, 1, 1)) {
                    createVerification(threeTimesPromise)

                    getTodayVerification(userId).path("verifiedPromiseCount").asInt() shouldBe expectedCount
                }
            }

            test("오늘 인증한 공약 수는 같은 날의 완료 공약 수, 완료 탭의 공약 수와 같다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)
                val completedPromise = createPromise(groupMemberId, monday, monday.plusDays(6))
                val completedTwicePromise = createPromise(groupMemberId, monday, monday.plusDays(6), dailyTargetCount = 2)
                val halfDonePromise = createPromise(groupMemberId, monday, monday.plusDays(6), dailyTargetCount = 2)
                createVerification(completedPromise)
                repeat(2) { createVerification(completedTwicePromise) }
                createVerification(halfDonePromise)

                val completedCountToday = dailyPromiseCounts(getPeriodAchievement(userId, today, today)).single().completed
                completedCountToday shouldBe 2
                val promiseCards = getPromises(userId, today.toString(), today.toString()).path("promises").values()
                promiseCards.count { it.path("isCompleted").asBoolean() } shouldBe completedCountToday
                getTodayVerification(userId).path("verifiedPromiseCount").asInt() shouldBe completedCountToday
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
                val seoulResponse = getTodayVerification(seoulUserId)
                seoulResponse.path("today").asString() shouldBe "2026-12-16"
                seoulResponse.path("verifiedPromiseCount").asInt() shouldBe 1
                val losAngelesResponse = getTodayVerification(losAngelesUserId)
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

                getTodayVerification(userId).path("verifiedPromiseCount").asInt() shouldBe 1

                clock.advance(Duration.ofNanos(1_000))
                val afterMidnight = getTodayVerification(userId)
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

                val response = getTodayVerification(userId)
                response.path("verifiedPromiseCount").asInt() shouldBe 1
            }

            test("공약 수와 인증 수가 늘어도 SQL 세 번으로 읽는다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)
                repeat(10) { createVerification(createPromise(groupMemberId, monday, monday.plusDays(6))) }

                countStatements { getTodayVerification(userId).path("verifiedPromiseCount").asInt() shouldBe 10 } shouldBe 3L
            }

            test("로그인하지 않았거나 토큰의 회원이 없으면 401로 응답한다") {
                assertUnauthorized("/api/v1/home/today-verification")
            }
        }

        context("GET /api/v1/home/achievements") {
            test("공약이 없으면 조회한 기간의 모든 날짜를 0으로 받는다") {
                val response = getPeriodAchievement(createUser())

                response.properties().map { it.key }.toSet() shouldBe setOf("startDate", "endDate", "promiseCount", "averageAchievementRate", "days")
                response.path("startDate").asString() shouldBe "2026-12-14"
                response.path("endDate").asString() shouldBe "2026-12-20"
                response.path("promiseCount").asInt() shouldBe 0
                response.path("averageAchievementRate").asInt() shouldBe 0
                response.path("days").first().properties().map { it.key }.toSet() shouldBe
                    setOf("date", "totalPromiseCount", "pendingPromiseCount", "completedPromiseCount")
                dailyPromiseCounts(response) shouldBe (0L..6L).map { DailyPromiseCount(monday.plusDays(it), 0, 0, 0) }
            }

            test("날짜마다 그날 진행하는 공약을 인증 전과 완료로 나누어 센다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)

                // 하루 두 번이 목표인 공약은 월요일에 한 번, 화요일에 두 번 인증한다. 화요일만 완료다.
                val twiceDailyPromise = createPromise(groupMemberId, monday, monday.plusDays(6), dailyTargetCount = 2)
                createVerification(twiceDailyPromise, noon(monday))
                repeat(2) { createVerification(twiceDailyPromise, noon(monday.plusDays(1))) }

                // 화요일에 시작해 목요일에 끝나는 공약은 시작일과 종료일에 인증한다.
                val threeDayPromise = createPromise(groupMemberId, monday.plusDays(1), monday.plusDays(3))
                createVerification(threeDayPromise, noon(monday.plusDays(1)))
                createVerification(threeDayPromise, noon(monday.plusDays(3)))

                dailyPromiseCounts(getPeriodAchievement(userId)) shouldBe listOf(
                    DailyPromiseCount(monday, total = 1, pending = 1, completed = 0),
                    DailyPromiseCount(monday.plusDays(1), total = 2, pending = 0, completed = 2),
                    DailyPromiseCount(monday.plusDays(2), total = 2, pending = 2, completed = 0),
                    DailyPromiseCount(monday.plusDays(3), total = 2, pending = 1, completed = 1),
                    DailyPromiseCount(monday.plusDays(4), total = 1, pending = 1, completed = 0),
                    DailyPromiseCount(monday.plusDays(5), total = 1, pending = 1, completed = 0),
                    DailyPromiseCount(monday.plusDays(6), total = 1, pending = 1, completed = 0),
                )
            }

            test("주간 목표를 채운 뒤 남은 날에는 인증 전으로 세지 않고 다음 주에 다시 센다") {
                val userId = createUser()

                // 2주 동안 주 3일이 목표다. 이번 주 화요일부터 목요일까지 3일을 채우고 토요일에 한 번 더 인증한다.
                val promiseId = createPromise(joinGroup(createGroup(), userId), monday, monday.plusDays(13), weeklyTargetDays = 3)
                createDailyVerifications(promiseId, monday.plusDays(1), 3)
                createVerification(promiseId, noon(monday.plusDays(5)))

                // 월요일은 목표를 채우기 전이라 인증 전으로 남고, 목표를 채운 뒤에 인증한 토요일은 완료로 센다.
                val twoWeeks = dailyPromiseCounts(getPeriodAchievement(userId, monday, monday.plusDays(13)))
                twoWeeks.map { it.pending } shouldBe listOf(1, 0, 0, 0, 0, 0, 0) + List(7) { 1 }
                twoWeeks.map { it.completed } shouldBe listOf(0, 1, 1, 1, 0, 1, 0) + List(7) { 0 }
                twoWeeks.map { it.total } shouldBe listOf(1, 1, 1, 1, 0, 1, 0) + List(7) { 1 }

                // 하루씩 조회해도 여러 날을 한 번에 조회한 값과 같다.
                for (dailyPromiseCount in twoWeeks) {
                    val date = dailyPromiseCount.date
                    dailyPromiseCounts(getPeriodAchievement(userId, date, date)) shouldBe listOf(dailyPromiseCount)
                }
            }

            test("하루 목표 횟수를 다 채우지 못한 날은 주간 목표를 채운 날로 세지 않는다") {
                val userId = createUser()

                // 주 1일, 하루 두 번이 목표다. 월요일에 한 번, 화요일에 두 번 인증한다.
                val promiseId = createPromise(joinGroup(createGroup(), userId), monday, monday.plusDays(6), weeklyTargetDays = 1, dailyTargetCount = 2)
                createVerification(promiseId, noon(monday))
                repeat(2) { createVerification(promiseId, noon(monday.plusDays(1))) }

                val week = dailyPromiseCounts(getPeriodAchievement(userId))
                week.map { it.pending } shouldBe listOf(1, 0, 0, 0, 0, 0, 0)
                week.map { it.completed } shouldBe listOf(0, 1, 0, 0, 0, 0, 0)
            }

            test("달성률은 조회한 주의 목표와 인증으로만 계산한다") {
                val userId = createUser()
                val lastMonday = monday.minusDays(7)

                // 4주 동안 매일이 목표다. 지난주에 7일, 이번 주에 월요일부터 수요일까지 3일 인증한다.
                val promiseId = createPromise(joinGroup(createGroup(), userId), lastMonday, lastMonday.plusDays(27))
                createDailyVerifications(promiseId, lastMonday, 10)

                // 지난주는 7 / 7로 100%다. 공약 전체 목표 28회로 나누면 25%가 된다.
                val lastWeek = getPeriodAchievement(userId, lastMonday, monday.minusDays(1))
                lastWeek.path("startDate").asString() shouldBe "2026-12-07"
                lastWeek.path("averageAchievementRate").asInt() shouldBe 100
                dailyPromiseCounts(lastWeek).map { it.completed } shouldBe List(7) { 1 }

                // 이번 주는 지난주 인증을 넣지 않고 3 / 7로 43%다.
                val thisWeek = getPeriodAchievement(userId)
                thisWeek.path("averageAchievementRate").asInt() shouldBe 43
                dailyPromiseCounts(thisWeek).map { it.completed } shouldBe listOf(1, 1, 1, 0, 0, 0, 0)

                // 두 주를 함께 조회하면 10 / 14로 71%다.
                getPeriodAchievement(userId, lastMonday, monday.plusDays(6)).path("averageAchievementRate").asInt() shouldBe 71
            }

            test("하루부터 달을 넘기는 31일까지 조회할 수 있다") {
                val userId = createUser()

                dailyPromiseCounts(getPeriodAchievement(userId, today, today)).map { it.date } shouldBe listOf(today)

                val month = dailyPromiseCounts(getPeriodAchievement(userId, monday, monday.plusDays(30)))
                month.map { it.date } shouldBe (0L..30L).map { monday.plusDays(it) }
            }

            test("기간이 31일을 넘거나 뒤집혔거나 날짜가 없거나 형식이 틀리면 400으로 응답한다") {
                val userId = createUser()

                listOf(
                    "?startDate=2026-12-14&endDate=2027-01-14",
                    "?startDate=2026-12-14&endDate=2026-12-13",
                    "?startDate=2026-12-14",
                    "?endDate=2026-12-14",
                    "?startDate=2026-12-14&endDate=20261220",
                ).forEach { query ->
                    val response = performGet("/api/v1/home/achievements$query", userId)
                    response.status shouldBe 400
                    jsonMapper.readTree(response.contentAsByteArray).path("code").asString() shouldBe "INVALID_INPUT"
                }
            }

            test("조회 기간에 걸치는 공약의 달성률만 평균해 반올림한다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)

                // 지난주 일요일에 끝난 공약은 7일 모두 인증해 100%를 채웠어도, 다음 주 월요일에 시작하는 공약은 0%여도 평균에 넣지 않는다.
                val promiseEndedLastWeek = createPromise(groupMemberId, monday.minusDays(7), monday.minusDays(1))
                createDailyVerifications(promiseEndedLastWeek, monday.minusDays(7), 7)
                createPromise(groupMemberId, monday.plusDays(7), monday.plusDays(13))

                // 이번 주 월요일에 끝나는 공약은 이번 주에 걸친 월요일 하루가 목표이고 인증해서 100%, 이번 주 일요일에 시작하는 공약은 0%다.
                val promiseEndingOnMonday = createPromise(groupMemberId, monday.minusDays(6), monday)
                createVerification(promiseEndingOnMonday, noon(monday))
                createPromise(groupMemberId, monday.plusDays(6), monday.plusDays(12))

                // 월요일부터 수요일까지 매일 인증한 공약은 100%다.
                val threeDayPromise = createPromise(groupMemberId, monday, monday.plusDays(2))
                createDailyVerifications(threeDayPromise, monday, 3)

                // (100 + 0 + 100) / 3 = 66.7을 반올림한다.
                val response = getPeriodAchievement(userId)
                response.path("promiseCount").asInt() shouldBe 3
                response.path("averageAchievementRate").asInt() shouldBe 67
            }

            test("달성률에는 하루 목표 횟수까지만 넣고 목표를 넘겨도 100을 넘지 않는다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)

                // 주 3일이 목표라 이번 주 목표는 3회다. 월요일에 12회를 인증해도 하루 목표 1회만 넣어 1 / 3로 33%다.
                val promiseId = createPromise(groupMemberId, monday, monday.plusDays(27), weeklyTargetDays = 3)
                repeat(12) { createVerification(promiseId, noon(monday)) }

                getPeriodAchievement(userId).path("averageAchievementRate").asInt() shouldBe 33

                // 3일 동안 하루 1회가 목표인 공약은 매일 2회씩 인증해도 3 / 3으로 100%다. (33 + 100) / 2 = 66.5를 반올림한다.
                val overAchievedPromise = createPromise(groupMemberId, monday, monday.plusDays(2))
                repeat(2) { createDailyVerifications(overAchievedPromise, monday, 3) }

                getPeriodAchievement(userId).path("averageAchievementRate").asInt() shouldBe 67
            }

            test("한 주에는 그 주 목표까지만 넣고 공약이 이틀만 걸친 주는 이틀을 목표로 한다") {
                val userId = createUser()

                // 지난주 수요일(12-09)부터 4주 동안 주 3일, 하루 1회 공약이다. 마지막 주는 월요일(1-4)과 화요일(1-5) 이틀만 걸친다.
                val lastMonday = monday.minusDays(7)
                val lastWednesday = monday.minusDays(5)
                val finalMonday = monday.plusDays(21)
                val promiseId = createPromise(joinGroup(createGroup(), userId), lastWednesday, lastWednesday.plusDays(27), weeklyTargetDays = 3)

                // 지난주 수요일부터 이번 주 화요일까지 7일과 마지막 주 월요일에 인증한다.
                createDailyVerifications(promiseId, lastWednesday, 7)
                createVerification(promiseId, noon(finalMonday))

                // 지난주는 5일을 인증해도 주간 목표 3회만 넣어 100%, 이번 주는 2 / 3로 67%, 마지막 주는 1 / 2로 50%다.
                getPeriodAchievement(userId, lastMonday, lastMonday.plusDays(6)).path("averageAchievementRate").asInt() shouldBe 100
                getPeriodAchievement(userId).path("averageAchievementRate").asInt() shouldBe 67
                getPeriodAchievement(userId, finalMonday, finalMonday.plusDays(6)).path("averageAchievementRate").asInt() shouldBe 50

                // 두 주를 함께 조회하면 지난주에 넘긴 이틀을 이번 주에 옮겨 넣지 않아 5 / 6으로 83%다.
                getPeriodAchievement(userId, lastMonday, monday.plusDays(6)).path("averageAchievementRate").asInt() shouldBe 83
            }

            test("종료된 모임, 나간 모임, 삭제된 공약과 인증, 다른 회원의 공약은 달성률과 날짜별 수에서 뺀다") {
                val userId = createUser()
                val friendId = createUser()
                val groupId = createGroup()
                val groupMemberId = joinGroup(groupId, userId)
                val promiseId = createPromise(groupMemberId, monday, monday.plusDays(6))
                createVerification(promiseId)
                softDelete(Verification::class.java, createVerification(promiseId, noon(monday)))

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
                val response = getPeriodAchievement(userId)
                response.path("promiseCount").asInt() shouldBe 1
                response.path("averageAchievementRate").asInt() shouldBe 14
                dailyPromiseCounts(response).map { it.total } shouldBe List(7) { 1 }
                dailyPromiseCounts(response).map { it.completed } shouldBe listOf(0, 0, 1, 0, 0, 0, 0)
            }

            test("공약 수와 상관없이 SQL 세 번으로 읽고 공약이 없으면 날짜별 인증 수를 읽지 않는다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)
                repeat(10) { createVerification(createPromise(groupMemberId, monday, monday.plusDays(6))) }

                // 회원, 공약, 날짜별 인증 수를 한 번씩 읽는다.
                countStatements { getPeriodAchievement(userId).path("promiseCount").asInt() shouldBe 10 } shouldBe 3L

                // 공약이 없으면 회원과 공약만 읽는다.
                val userWithoutPromiseId = createUser()
                countStatements {
                    getPeriodAchievement(userWithoutPromiseId).path("promiseCount").asInt() shouldBe 0
                } shouldBe 2L
            }

            test("로그인하지 않았거나 토큰의 회원이 없으면 401로 응답한다") {
                assertUnauthorized("/api/v1/home/achievements?startDate=2026-12-14&endDate=2026-12-20")
            }
        }

        context("GET /api/v1/home/promises") {
            test("모임과 공약이 없는 신규 회원은 조회한 기간과 빈 목록을 받는다") {
                val response = getPromises(createUser(), "2026-12-16", "2026-12-16")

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

                getPromises(userId, "2026-12-16", "2026-12-16").path("promises").values().map { it.path("promiseId").asString() } shouldBe listOf(startsToday, endsToday)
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

                val cards = getPromises(userId, "2026-12-16", "2026-12-16").path("promises").values()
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
                val pendingCard = getPromises(userId, "2026-12-16", "2026-12-16").path("promises").single()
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
                getPromises(userId, "2026-12-16", "2026-12-16").path("promises").single().path("isCompleted").asBoolean() shouldBe true
                createVerification(promiseId)
                val completedCard = getPromises(userId, "2026-12-16", "2026-12-16").path("promises").single()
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

                val pending = getPromises(userId, "2026-12-14", "2026-12-18").path("promises").single()
                pending.path("verificationCount").asInt() shouldBe 2
                pending.path("targetCount").asInt() shouldBe 3
                pending.path("isCompleted").asBoolean() shouldBe false

                createVerification(promiseId)
                val completed = getPromises(userId, "2026-12-14", "2026-12-18").path("promises").single()
                completed.path("verificationCount").asInt() shouldBe 3
                completed.path("isCompleted").asBoolean() shouldBe true
            }

            test("주간 목표를 채운 공약은 남은 날의 목록에서 빠지고 날짜별 공약 수와 카드 수가 같다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)

                // 주 3일 공약은 월요일부터 수요일까지 3일을 채우고 토요일에 한 번 더 인증한다. 매일 공약은 월요일에만 인증한다.
                val threeDaysPromise = createPromise(groupMemberId, monday, monday.plusDays(13), weeklyTargetDays = 3)
                createDailyVerifications(threeDaysPromise, monday, 3)
                createVerification(threeDaysPromise, noon(monday.plusDays(5)))
                val everydayPromise = createPromise(groupMemberId, monday, monday.plusDays(13))
                createVerification(everydayPromise, noon(monday))

                val dates = (0L..7L).map { monday.plusDays(it) }
                val cardsByDate = dates.associateWith { getPromises(userId, it.toString(), it.toString()).path("promises").values() }
                val datesWithThreeDaysPromise = dates.filter { date ->
                    cardsByDate.getValue(date).any { it.path("promiseId").asString() == threeDaysPromise }
                }

                // 목요일, 금요일, 일요일에는 빠지고 다음 주 월요일에 다시 나온다.
                datesWithThreeDaysPromise shouldBe listOf(0L, 1L, 2L, 5L, 7L).map { monday.plusDays(it) }

                for (dailyPromiseCount in dailyPromiseCounts(getPeriodAchievement(userId, dates.first(), dates.last()))) {
                    val cards = cardsByDate.getValue(dailyPromiseCount.date)
                    cards.size shouldBe dailyPromiseCount.total
                    cards.count { it.path("isCompleted").asBoolean() } shouldBe dailyPromiseCount.completed
                }
            }

            test("한 주를 조회하면 주간 목표로 완료를 판정하고 하루에 몰아서 한 인증은 하루 목표까지만 센다") {
                val userId = createUser()
                val promiseId = createPromise(joinGroup(createGroup(), userId), monday, monday.plusDays(6), weeklyTargetDays = 3)
                repeat(3) { createVerification(promiseId, noon(monday)) }

                // 월요일에 세 번 인증해도 하루만 채운 것이라 주 3일 목표는 아직 완료가 아니다.
                val pendingCard = getPromises(userId, "2026-12-14", "2026-12-20").path("promises").single()
                pendingCard.path("verificationCount").asInt() shouldBe 3
                pendingCard.path("targetCount").asInt() shouldBe 3
                pendingCard.path("isCompleted").asBoolean() shouldBe false

                createDailyVerifications(promiseId, monday.plusDays(1), 2)
                getPromises(userId, "2026-12-14", "2026-12-20").path("promises").single().path("isCompleted").asBoolean() shouldBe true
            }

            test("달성률은 조회 시작일 전의 인증까지 누적해 계산하고 목표를 넘겨도 100을 넘지 않는다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)

                // 주 3일 하루 2회로 2주를 진행하면 목표는 12회다. 지난주 월~수요일에 하루 1회씩 3회와 이번 주 월요일 2회를 합친 5회는 5 / 12로 42%다.
                val twoWeekPromise = createPromise(groupMemberId, monday.minusDays(7), monday.plusDays(6), weeklyTargetDays = 3, dailyTargetCount = 2)
                createDailyVerifications(twoWeekPromise, monday.minusDays(7), 3)
                repeat(2) { createVerification(twoWeekPromise, noon(monday)) }

                // 3일 동안 하루 1회가 목표인 공약은 매일 2회씩 6회를 인증해도 하루 목표 1회씩만 넣어 3 / 3으로 100%다.
                val overAchievedPromise = createPromise(groupMemberId, monday, monday.plusDays(2))
                repeat(2) { createDailyVerifications(overAchievedPromise, monday, 3) }

                val achievementRates = getPromises(userId, "2026-12-16", "2026-12-16").path("promises").values().associate { it.path("promiseId").asString() to it.path("achievementRate").asInt() }
                achievementRates shouldBe mapOf(twoWeekPromise to 42, overAchievedPromise to 100)
            }

            test("지난 날짜를 조회하면 그날까지의 인증으로만 달성률을 계산한다") {
                val userId = createUser()
                val promiseId = createPromise(joinGroup(createGroup(), userId), monday, monday.plusDays(6))
                createDailyVerifications(promiseId, monday, 3)

                // 목표 7회 중 월요일까지는 1회라 14%, 수요일까지는 3회라 43%다.
                val mondayCard = getPromises(userId, "2026-12-14", "2026-12-14").path("promises").single()
                mondayCard.path("achievementRate").asInt() shouldBe 14
                val wednesdayCard = getPromises(userId, "2026-12-16", "2026-12-16").path("promises").single()
                wednesdayCard.path("achievementRate").asInt() shouldBe 43
            }

            test("카드의 인증 수와 완료 여부는 그날 인증을 모두 세고 달성률에는 하루 목표 횟수까지만 넣는다") {
                val userId = createUser()
                val promiseId = createPromise(joinGroup(createGroup(), userId), monday, monday.plusDays(6))
                repeat(3) { createVerification(promiseId) }

                // 하루 1회 목표에 오늘 3회 인증하면 카드에는 3회를 그대로 보여 주고 완료다.
                // 달성률은 오늘 1회만 넣어 목표 7회 중 1회, 1 / 7을 반올림한 14%다. 상한이 없으면 3 / 7로 43%가 된다.
                val card = getPromises(userId, "2026-12-16", "2026-12-16").path("promises").single()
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

                getPromises(userId, "2026-12-14", "2026-12-14").path("promises").single().path("verificationCount").asInt() shouldBe 1
                getPromises(userId, "2026-12-15", "2026-12-15").path("promises").single().path("verificationCount").asInt() shouldBe 1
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
                val response = getPromises(userId, "2026-12-15", "2026-12-16")
                val card = response.path("promises").single()
                card.path("promiseId").asString() shouldBe visiblePromise
                card.path("verificationCount").asInt() shouldBe 1
                card.path("achievementRate").asInt() shouldBe 14
            }

            test("공약 수와 무관하게 SQL 세 번으로 읽는다") {
                val userId = createUser()
                val groupMemberId = joinGroup(createGroup(), userId)
                repeat(10) { createVerification(createPromise(groupMemberId, LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 20))) }

                // 회원, 공약과 모임, 종료일까지의 날짜별 인증 수를 한 번씩 읽는다.
                countStatements { getPromises(userId, "2026-12-14", "2026-12-20").path("promises").size() shouldBe 10 } shouldBe 3L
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
                    val response = performGet("/api/v1/home/promises?$query", userId)
                    response.status shouldBe 400
                    jsonMapper.readTree(response.contentAsByteArray).path("code").asString() shouldBe "INVALID_INPUT"
                }
            }

            test("로그인하지 않았거나 토큰의 회원이 없으면 401로 응답한다") {
                assertUnauthorized("/api/v1/home/promises?startDate=2026-12-16&endDate=2026-12-16")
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

    private fun getTodayVerification(
        userId: String,
    ): JsonNode {
        return getData("/api/v1/home/today-verification", userId)
    }

    // 기간을 넘기지 않으면 이번 주 월요일부터 일요일까지 조회한다.
    private fun getPeriodAchievement(
        userId: String,
        startDate: LocalDate = monday,
        endDate: LocalDate = monday.plusDays(6),
    ): JsonNode {
        return getData("/api/v1/home/achievements?startDate=$startDate&endDate=$endDate", userId)
    }

    private fun getPromises(
        userId: String,
        startDate: String,
        endDate: String,
    ): JsonNode {
        return getData("/api/v1/home/promises?startDate=$startDate&endDate=$endDate", userId)
    }

    private fun dailyPromiseCounts(
        response: JsonNode,
    ): List<DailyPromiseCount> {
        return response.path("days").values().map {
            DailyPromiseCount(
                date = LocalDate.parse(it.path("date").asString()),
                total = it.path("totalPromiseCount").asInt(),
                pending = it.path("pendingPromiseCount").asInt(),
                completed = it.path("completedPromiseCount").asInt(),
            )
        }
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
        groupName: String = "책 읽는 모임",
    ): String {
        return transaction.execute {
            val group = Group.create(groupName, "HM%06d".format(++fixtureSequence), 10)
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
            val verification = Verification.create(promiseId, "오늘도 책을 읽고 인증 기록을 남겼어요", verifiedAt, owner.localDateAt(verifiedAt))
            entityManager.persist(verification)

            verification.id
        }
    }

    // 첫날부터 하루에 한 번씩 이어서 인증한다. 같은 날 인증은 하루 목표까지만 달성률에 넣으므로 진행을 쌓을 때는 날짜를 나눈다.
    private fun createDailyVerifications(
        promiseId: String,
        firstDay: LocalDate,
        dayCount: Int,
    ) {
        repeat(dayCount) { day ->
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

    private data class DailyPromiseCount(
        val date: LocalDate,
        val total: Int,
        val pending: Int,
        val completed: Int,
    )
}
