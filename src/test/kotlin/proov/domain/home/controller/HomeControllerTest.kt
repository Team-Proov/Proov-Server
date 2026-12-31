package proov.domain.home.controller

import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.transaction.support.TransactionTemplate
import proov.common.IntegrationSpec
import proov.common.countStatements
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
    private val weeklyCalendarPath = "/api/v1/home/calendar?startDate=$monday&endDate=${monday.plusDays(6)}"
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
                repeat(3) { fixture.saveVerificationOn(threeTimesPromise, today.minusDays(1)) }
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

                entityManager.countStatements { getData("/api/v1/home/today-verification", userId).path("verifiedPromiseCount").asInt() shouldBe 10 } shouldBe 2L
            }
        }

        context("GET /api/v1/home/average-achievements") {
            test("공약이 없으면 평균 달성률 0을 받는다") {
                val response = getData("/api/v1/home/average-achievements?startDate=2026-12-14&endDate=2026-12-20", fixture.saveUser())

                response.properties().map { it.key }.toSet() shouldBe setOf("averageAchievementRate")
                response.path("averageAchievementRate").asInt() shouldBe 0
            }

            test("달성률은 조회한 주의 목표와 인증으로만 계산한다") {
                val userId = fixture.saveUser()
                val lastMonday = monday.minusDays(7)

                // 4주 동안 매일이 목표다. 지난주에 7일, 이번 주에 월요일부터 수요일까지 3일 인증한다.
                val promiseId = fixture.savePromise(fixture.joinGroup(fixture.saveGroup(), userId), lastMonday, lastMonday.plusDays(27))
                fixture.saveDailyVerifications(promiseId, lastMonday, 10)

                // 지난주는 7 / 7로 100%다. 공약 전체 목표 28회로 나누면 25%가 된다.
                getAverageAchievementRate(userId, lastMonday, monday.minusDays(1)) shouldBe 100

                // 이번 주는 지난주 인증을 넣지 않고 3 / 7로 43%다.
                getAverageAchievementRate(userId) shouldBe 43

                // 두 주를 함께 조회하면 10 / 14로 71%다.
                getAverageAchievementRate(userId, lastMonday, monday.plusDays(6)) shouldBe 71
            }

            test("API 문서에 시작일과 종료일을 필수로 표시한다") {
                val response = mockMvc.perform(get("/v3/api-docs")).andReturn().response
                val parameters = jsonMapper.readTree(response.contentAsByteArray).path("paths").path("/api/v1/home/average-achievements").path("get").path("parameters").values()

                parameters.associate { it.path("name").asString() to it.path("required").asBoolean() } shouldBe mapOf("startDate" to true, "endDate" to true)
            }

            test("시작일과 종료일이 같으면 그 하루만 조회하고 31일까지 조회할 수 있다") {
                val userId = fixture.saveUser()
                val promiseId = fixture.savePromise(fixture.joinGroup(fixture.saveGroup(), userId), monday, monday.plusDays(6))
                fixture.saveVerification(promiseId)

                // 7일 중 오늘 하루만 인증했다. 오늘만 조회하면 1 / 1, 31일을 조회하면 1 / 7이다.
                getAverageAchievementRate(userId, today, today) shouldBe 100
                getAverageAchievementRate(userId, monday, monday.plusDays(30)) shouldBe 14
            }

            test("잘못된 기간은 400으로 응답하고 이유를 알려 준다") {
                val userId = fixture.saveUser()

                for ((period, expectedMessage) in listOf(
                    "startDate=2026-12-14&endDate=2026-12-13" to "시작일은 종료일보다 늦을 수 없습니다.",
                    "startDate=2026-12-14&endDate=2027-01-14" to "조회 기간은 최대 31일입니다.",
                    "startDate=2026-12-14" to "종료일은 필수입니다.",
                    "endDate=2026-12-14" to "시작일은 필수입니다.",
                    "startDate=2026-12-14&endDate=20261220" to "올바른 형식이 아닙니다.",
                )) {
                    val response = performGet("/api/v1/home/average-achievements?$period", userId)
                    val body = jsonMapper.readTree(response.contentAsByteArray)

                    response.status shouldBe 400
                    body.path("code").asString() shouldBe "INVALID_INPUT"
                    body.path("errors").values().map { it.asString() } shouldBe listOf(expectedMessage)
                }
            }

            test("조회 기간에 걸치는 공약의 달성률만 평균해 반올림한다") {
                val userId = fixture.saveUser()
                val groupMemberId = fixture.joinGroup(fixture.saveGroup(), userId)

                // 지난주 일요일에 끝난 공약은 7일 모두 인증해 100%를 채웠어도, 다음 주 월요일에 시작하는 공약은 0%여도 평균에 넣지 않는다.
                val promiseEndedLastWeek = fixture.savePromise(groupMemberId, monday.minusDays(7), monday.minusDays(1))
                fixture.saveDailyVerifications(promiseEndedLastWeek, monday.minusDays(7), 7)
                fixture.savePromise(groupMemberId, monday.plusDays(7), monday.plusDays(13))

                // 이번 주 월요일에 끝나는 공약은 이번 주에 걸친 월요일 하루가 목표이고 인증해서 100%, 이번 주 일요일에 시작하는 공약은 0%다.
                val promiseEndingOnMonday = fixture.savePromise(groupMemberId, monday.minusDays(6), monday)
                fixture.saveVerificationOn(promiseEndingOnMonday, monday)
                fixture.savePromise(groupMemberId, monday.plusDays(6), monday.plusDays(12))

                // 월요일부터 수요일까지 매일 인증한 공약은 100%다.
                val threeDayPromise = fixture.savePromise(groupMemberId, monday, monday.plusDays(2))
                fixture.saveDailyVerifications(threeDayPromise, monday, 3)

                // (100 + 0 + 100) / 3 = 66.7을 반올림한다.
                getAverageAchievementRate(userId) shouldBe 67
            }

            test("주 3일 하루 2회 공약은 6일간 한 번씩 인증해도 주간 50%이고 매일 50%다") {
                clock.reset(Instant.parse("2026-12-19T03:00:00Z"))
                val userId = fixture.saveUser()
                val groupMemberId = fixture.joinGroup(fixture.saveGroup(), userId)
                val promiseId = fixture.savePromise(groupMemberId, monday, monday.plusDays(6), weeklyTargetDays = 3, dailyTargetCount = 2)

                // 인증한 날이 늘어도 상위 3일의 인증 수는 1, 1, 1로 같다.
                fixture.saveDailyVerifications(promiseId, monday, 3)
                getAverageAchievementRate(userId) shouldBe 50
                fixture.saveDailyVerifications(promiseId, monday.plusDays(3), 3)
                getAverageAchievementRate(userId) shouldBe 50

                // 주간 집계에 포함되지 않은 날도 캘린더에는 그날의 실적이 남는다.
                val days = getData(weeklyCalendarPath, userId).path("days").values()
                days.map { it.path("achievementRate").asInt() } shouldBe listOf(50, 50, 50, 50, 50, 50, 0)
                getData("/api/v1/home/today-verification", userId).path("verifiedPromiseCount").asInt() shouldBe 0
            }

            test("나중에 하루 목표를 채운 날은 먼저 부분 달성한 날을 대신하고 다음 주와 섞이지 않는다") {
                val userId = fixture.saveUser()
                val groupMemberId = fixture.joinGroup(fixture.saveGroup(), userId)
                val sunday = monday.plusDays(6)
                val nextMonday = monday.plusWeeks(1)
                val promiseId = fixture.savePromise(groupMemberId, monday, monday.plusDays(13), weeklyTargetDays = 3, dailyTargetCount = 2)

                // 먼저 인증한 세 날은 1회씩이다. 일요일에 3회 인증하면 2, 1, 1로 4/6을 인정한다.
                fixture.saveDailyVerifications(promiseId, monday, 3)
                repeat(3) { fixture.saveVerificationOn(promiseId, sunday) }
                getAverageAchievementRate(userId) shouldBe 67

                // 다음 월요일부터는 별도 집계다. 두 주의 총합은 (4 + 2) / 12다.
                repeat(2) { fixture.saveVerificationOn(promiseId, nextMonday) }
                getAverageAchievementRate(userId, monday, nextMonday.plusDays(6)) shouldBe 50
            }

            test("달성률에는 하루 목표 횟수까지만 넣고 목표를 넘겨도 100을 넘지 않는다") {
                val userId = fixture.saveUser()
                val groupMemberId = fixture.joinGroup(fixture.saveGroup(), userId)

                // 주 3일이 목표라 이번 주 목표는 3회다. 월요일에 12회를 인증해도 하루 목표 1회만 넣어 1 / 3로 33%다.
                val promiseId = fixture.savePromise(groupMemberId, monday, monday.plusDays(27), weeklyTargetDays = 3)
                repeat(12) { fixture.saveVerificationOn(promiseId, monday) }

                getAverageAchievementRate(userId) shouldBe 33

                // 3일 동안 하루 1회가 목표인 공약은 매일 2회씩 인증해도 3 / 3으로 100%다. (33 + 100) / 2 = 66.5를 반올림한다.
                val overAchievedPromise = fixture.savePromise(groupMemberId, monday, monday.plusDays(2))
                repeat(2) { fixture.saveDailyVerifications(overAchievedPromise, monday, 3) }

                getAverageAchievementRate(userId) shouldBe 67
            }

            test("한 주에는 그 주 목표까지만 넣고 공약이 이틀만 걸친 주는 이틀을 목표로 한다") {
                val userId = fixture.saveUser()

                // 지난주 수요일(12-09)부터 4주 동안 주 3일, 하루 1회 공약이다. 마지막 주는 월요일(1-4)과 화요일(1-5) 이틀만 걸친다.
                val lastMonday = monday.minusDays(7)
                val lastWednesday = monday.minusDays(5)
                val finalMonday = monday.plusDays(21)
                val promiseId = fixture.savePromise(fixture.joinGroup(fixture.saveGroup(), userId), lastWednesday, lastWednesday.plusDays(27), weeklyTargetDays = 3)

                // 지난주 수요일부터 이번 주 화요일까지 7일과 마지막 주 월요일에 인증한다.
                fixture.saveDailyVerifications(promiseId, lastWednesday, 7)
                fixture.saveVerificationOn(promiseId, finalMonday)

                // 지난주는 5일을 인증해도 주간 목표 3회만 넣어 100%, 이번 주는 2 / 3로 67%, 마지막 주는 1 / 2로 50%다.
                getAverageAchievementRate(userId, lastMonday, lastMonday.plusDays(6)) shouldBe 100
                getAverageAchievementRate(userId) shouldBe 67
                getAverageAchievementRate(userId, finalMonday, finalMonday.plusDays(6)) shouldBe 50

                // 두 주를 함께 조회하면 지난주에 넘긴 이틀을 이번 주에 옮겨 넣지 않아 5 / 6으로 83%다.
                getAverageAchievementRate(userId, lastMonday, monday.plusDays(6)) shouldBe 83
            }

            test("종료된 모임, 나간 모임, 삭제된 공약과 인증, 다른 회원의 공약은 달성률에서 뺀다") {
                val userId = fixture.saveUser()
                val friendId = fixture.saveUser()
                val groupId = fixture.saveGroup()
                val groupMemberId = fixture.joinGroup(groupId, userId)
                val promiseId = fixture.savePromise(groupMemberId, monday, monday.plusDays(6))
                fixture.saveVerification(promiseId)
                fixture.softDelete(Verification::class.java, fixture.saveVerificationOn(promiseId, monday))

                val deletedPromise = fixture.savePromise(groupMemberId, monday, monday.plusDays(6))
                fixture.softDelete(Promise::class.java, deletedPromise)
                fixture.savePromise(fixture.joinGroup(groupId, friendId), monday, monday.plusDays(6))
                val endedGroupId = fixture.saveGroup()
                fixture.savePromise(fixture.joinGroup(endedGroupId, userId), monday, monday.plusDays(6))
                fixture.endGroup(endedGroupId)
                val leftGroupMemberId = fixture.joinGroup(fixture.saveGroup(), userId)
                fixture.savePromise(leftGroupMemberId, monday, monday.plusDays(6))
                fixture.softDelete(GroupMember::class.java, leftGroupMemberId)
                val deletedGroupId = fixture.saveGroup()
                fixture.savePromise(fixture.joinGroup(deletedGroupId, userId), monday, monday.plusDays(6))
                fixture.softDelete(Group::class.java, deletedGroupId)

                // 남은 공약은 목표 7회 중 1회라 14%다.
                getAverageAchievementRate(userId) shouldBe 14
            }

            test("공약 수와 상관없이 SQL 세 번으로 읽고 공약이 없으면 날짜별 인증 수를 읽지 않는다") {
                val userId = fixture.saveUser()
                val groupMemberId = fixture.joinGroup(fixture.saveGroup(), userId)
                repeat(10) { fixture.saveVerification(fixture.savePromise(groupMemberId, monday, monday.plusDays(6))) }

                // 회원, 공약, 날짜별 인증 수를 한 번씩 읽는다. 공약마다 7회 중 1회라 평균은 14%다.
                entityManager.countStatements { getAverageAchievementRate(userId) shouldBe 14 } shouldBe 3L

                // 공약이 없으면 회원과 공약만 읽는다.
                val userWithoutPromiseId = fixture.saveUser()
                entityManager.countStatements {
                    getAverageAchievementRate(userWithoutPromiseId) shouldBe 0
                } shouldBe 2L
            }
        }

        context("GET /api/v1/home/today-promises") {
            test("모임과 공약이 없는 신규 회원은 빈 목록을 받는다") {
                val response = getData("/api/v1/home/today-promises", fixture.saveUser())

                response.properties().map { it.key }.toSet() shouldBe setOf("totalCount", "pendingCount", "completedCount", "promises")
                listOf("totalCount", "pendingCount", "completedCount").map { response.path(it).asInt() } shouldBe listOf(0, 0, 0)
                response.path("promises").isEmpty shouldBe true
            }

            test("상태를 생략하면 전체를 반환하고 인증 전과 완료는 해당 카드만 최근 생성 순으로 반환한다") {
                val userId = fixture.saveUser()
                val memberId = fixture.joinGroup(fixture.saveGroup(), userId)
                val unverified = fixture.savePromise(memberId, monday, monday.plusDays(6))
                val completedToday = fixture.savePromise(memberId, monday, monday.plusDays(6))
                val partiallyVerified = fixture.savePromise(memberId, monday, monday.plusDays(6), dailyTargetCount = 2)
                val completedThisWeek = fixture.savePromise(memberId, monday, monday.plusDays(6), weeklyTargetDays = 2)
                fixture.saveVerification(completedToday)
                fixture.saveVerification(partiallyVerified)
                fixture.saveDailyVerifications(completedThisWeek, monday, 2)

                val all = getData("/api/v1/home/today-promises", userId)
                val pending = getData("/api/v1/home/today-promises?status=PENDING", userId)
                val completed = getData("/api/v1/home/today-promises?status=COMPLETED", userId)

                all.findValuesAsString("promiseId") shouldBe listOf(completedThisWeek, partiallyVerified, completedToday, unverified)
                pending.findValuesAsString("promiseId") shouldBe listOf(partiallyVerified, unverified)
                completed.findValuesAsString("promiseId") shouldBe listOf(completedThisWeek, completedToday)

                // 탭을 바꿔도 나머지 탭의 건수를 별도로 요청할 필요가 없다.
                for (response in listOf(all, pending, completed)) {
                    listOf("totalCount", "pendingCount", "completedCount").map { response.path(it).asInt() } shouldBe listOf(4, 2, 2)
                }
            }

            test("선택한 상태의 공약이 없으면 빈 목록과 전체 집계가 함께 내려간다") {
                val userId = fixture.saveUser()
                fixture.savePromise(fixture.joinGroup(fixture.saveGroup(), userId), monday, monday.plusDays(6))

                val response = getData("/api/v1/home/today-promises?status=COMPLETED", userId)

                response.path("promises").isEmpty shouldBe true
                listOf("totalCount", "pendingCount", "completedCount").map { response.path(it).asInt() } shouldBe listOf(1, 1, 0)
            }

            test("상태는 대소문자를 구분하지 않고 빈 값이나 없는 상태면 400으로 응답한다") {
                val userId = fixture.saveUser()
                val promiseId = fixture.savePromise(fixture.joinGroup(fixture.saveGroup(), userId), monday, monday.plusDays(6))

                getData("/api/v1/home/today-promises?status=pending", userId).findValuesAsString("promiseId") shouldBe listOf(promiseId)
                for (status in listOf("UNKNOWN", "")) {
                    val response = performGet("/api/v1/home/today-promises?status=$status", userId)

                    response.status shouldBe 400
                    jsonMapper.readTree(response.contentAsByteArray).path("code").asString() shouldBe "INVALID_INPUT"
                }
            }

            test("오늘 진행하는 공약을 모두 담고 시작일과 종료일 당일도 포함한다") {
                val userId = fixture.saveUser()
                val groupMemberId = fixture.joinGroup(fixture.saveGroup(), userId)
                fixture.savePromise(groupMemberId, today.minusDays(3), today.minusDays(1))
                fixture.savePromise(groupMemberId, today.plusDays(1), today.plusDays(3))
                val endsToday = fixture.savePromise(groupMemberId, today.minusDays(2), today)
                val startsToday = fixture.savePromise(groupMemberId, today, today.plusDays(2))

                getData("/api/v1/home/today-promises", userId).findValuesAsString("promiseId") shouldBe listOf(startsToday, endsToday)
            }

            test("공약을 만든 순서의 내림차순으로 정렬하고 모임 참가 순서는 쓰지 않는다") {
                val userId = fixture.saveUser()
                val earlierGroupMemberId = fixture.joinGroup(fixture.saveGroup("먼저 참여한 모임"), userId)
                val laterGroupMemberId = fixture.joinGroup(fixture.saveGroup("나중에 참여한 모임"), userId)

                // 먼저 참여한 모임의 공약을 가운데에 만들어 모임 순서와 만든 순서가 다르게 한다.
                val first = fixture.savePromise(laterGroupMemberId, monday, monday.plusDays(6))
                val second = fixture.savePromise(earlierGroupMemberId, monday, monday.plusDays(6))
                val third = fixture.savePromise(laterGroupMemberId, monday, monday.plusDays(6))
                val fourth = fixture.savePromise(earlierGroupMemberId, monday, monday.plusDays(6))

                val response = getData("/api/v1/home/today-promises", userId)
                response.findValuesAsString("promiseId") shouldBe listOf(fourth, third, second, first)
                response.path("promises").values().map { it.path("groupName").asString() } shouldBe listOf("먼저 참여한 모임", "나중에 참여한 모임", "먼저 참여한 모임", "나중에 참여한 모임")
            }

            test("오늘 인증 수가 하루 목표에 못 미치면 인증 전이고 목표를 채우면 완료다") {
                val userId = fixture.saveUser()
                val groupId = fixture.saveGroup("아침 모임")
                val promiseId = fixture.savePromise(fixture.joinGroup(groupId, userId), monday, monday.plusDays(6), dailyTargetCount = 2)
                fixture.saveVerificationOn(promiseId, today.minusDays(1))
                fixture.saveVerification(promiseId)

                // 하루 두 번이 목표인 공약에 오늘 한 번만 인증하면 아직 인증 전이다. 어제 인증은 오늘 목표에 넣지 않는다.
                val pendingCard = getData("/api/v1/home/today-promises", userId).path("promises").single()
                pendingCard.properties().map { it.key }.toSet() shouldBe setOf("promiseId", "promiseTitle", "groupId", "groupName", "isCompleted")
                pendingCard.path("promiseId").asString() shouldBe promiseId
                pendingCard.path("promiseTitle").asString() shouldBe "책 읽기"
                pendingCard.path("groupId").asString() shouldBe groupId
                pendingCard.path("groupName").asString() shouldBe "아침 모임"
                pendingCard.path("isCompleted").asBoolean() shouldBe false

                // 두 번째 인증으로 하루 목표를 채우면 완료가 되고, 목표보다 많이 인증해도 완료를 유지한다.
                fixture.saveVerification(promiseId)
                getData("/api/v1/home/today-promises", userId).path("completedCount").asInt() shouldBe 1
                fixture.saveVerification(promiseId)
                getData("/api/v1/home/today-promises", userId).path("completedCount").asInt() shouldBe 1
            }

            test("주간 목표를 채운 공약은 남은 날의 목록에 완료로 남는다") {
                val userId = fixture.saveUser()

                // 2주 동안 주 3일이 목표다. 월요일부터 수요일까지 3일을 채운다.
                val promiseId = fixture.savePromise(fixture.joinGroup(fixture.saveGroup(), userId), monday, monday.plusDays(13), weeklyTargetDays = 3)
                fixture.saveDailyVerifications(promiseId, monday, 3)

                // 목요일부터 일요일까지는 인증하지 않아도 완료이고, 다음 주 월요일에는 다시 인증 전이다.
                val completions = (0L..7L).map { monday.plusDays(it) }.map { date ->
                    clock.reset(date.atTime(12, 0).atZone(ZoneId.of("Asia/Seoul")).toInstant())
                    getData("/api/v1/home/today-promises", userId).path("promises").single().path("isCompleted").asBoolean()
                }
                completions shouldBe listOf(true, true, true, true, true, true, true, false)
            }

            test("하루에 몰아서 한 인증은 하루만 채운 것으로 봐 주간 목표를 채우지 않는다") {
                val userId = fixture.saveUser()
                val promiseId = fixture.savePromise(fixture.joinGroup(fixture.saveGroup(), userId), monday, monday.plusDays(6), weeklyTargetDays = 3)
                repeat(3) { fixture.saveVerificationOn(promiseId, monday) }

                getData("/api/v1/home/today-promises", userId).path("pendingCount").asInt() shouldBe 1

                fixture.saveDailyVerifications(promiseId, monday.plusDays(1), 2)
                getData("/api/v1/home/today-promises", userId).path("completedCount").asInt() shouldBe 1
            }

            test("시간대를 바꿔 현지 날짜가 전날이 되어도 이번 주에 이미 채운 목표를 유지한다") {
                // 서울 수요일 00:30은 LA 화요일 07:30이다. 월요일과 수요일에 각각 하루 목표를 채웠다.
                clock.reset(Instant.parse("2026-12-15T15:30:00Z"))
                val userId = fixture.saveUser()
                val promiseId = fixture.savePromise(fixture.joinGroup(fixture.saveGroup(), userId), monday, monday.plusDays(6), weeklyTargetDays = 2)
                fixture.saveVerificationOn(promiseId, monday)
                fixture.saveVerification(promiseId)

                transaction.executeWithoutResult {
                    entityManager.find(User::class.java, userId).updateTimeZone(ZoneId.of("America/Los_Angeles"))
                }

                getData("/api/v1/home/today-promises", userId).path("completedCount").asInt() shouldBe 1
                getData("/api/v1/home/today-promises?status=COMPLETED", userId).findValuesAsString("promiseId") shouldBe listOf(promiseId)
            }

            test("하루 2회 목표를 6일간 한 번씩 인증하면 채운 날이 없어 주 3일 공약도 완료되지 않는다") {
                clock.reset(Instant.parse("2026-12-19T03:00:00Z"))
                val userId = fixture.saveUser()
                val groupMemberId = fixture.joinGroup(fixture.saveGroup(), userId)
                val promiseId = fixture.savePromise(groupMemberId, monday, monday.plusDays(6), weeklyTargetDays = 3, dailyTargetCount = 2)
                fixture.saveDailyVerifications(promiseId, monday, 6)

                getData("/api/v1/home/today-promises", userId).path("pendingCount").asInt() shouldBe 1
            }

            test("인증은 회원 시간대의 자정으로 나눈 저장된 날짜로 센다") {
                val userId = fixture.saveUser(ZoneId.of("America/Los_Angeles"))
                val promiseId = fixture.savePromise(fixture.joinGroup(fixture.saveGroup(), userId), monday, monday.plusDays(6), dailyTargetCount = 2)
                fixture.saveVerification(promiseId, Instant.parse("2026-12-15T07:59:59.999999Z"))
                fixture.saveVerification(promiseId, Instant.parse("2026-12-15T08:00:00Z"))

                // 로스앤젤레스의 오늘은 12-15라 자정 뒤의 인증 하나만 오늘 목표에 넣는다.
                getData("/api/v1/home/today-promises", userId).path("pendingCount").asInt() shouldBe 1

                fixture.saveVerification(promiseId, Instant.parse("2026-12-15T08:00:01Z"))
                getData("/api/v1/home/today-promises", userId).path("completedCount").asInt() shouldBe 1
            }

            test("종료된 모임, 나간 모임, 삭제된 공약과 인증, 다른 회원의 공약은 뺀다") {
                val userId = fixture.saveUser()
                val friendId = fixture.saveUser()
                val groupId = fixture.saveGroup()
                val groupMemberId = fixture.joinGroup(groupId, userId)
                val visiblePromise = fixture.savePromise(groupMemberId, monday, monday.plusDays(6))

                // 하루 1회가 목표라 삭제한 인증까지 세면 완료로 잘못 나온다.
                val deletedVerification = fixture.saveVerificationOn(visiblePromise, today)
                fixture.softDelete(Verification::class.java, deletedVerification)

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

                val card = getData("/api/v1/home/today-promises", userId).path("promises").single()
                card.path("promiseId").asString() shouldBe visiblePromise
                card.path("isCompleted").asBoolean() shouldBe false
            }

            test("공약 수와 무관하게 SQL 두 번으로 읽는다") {
                val userId = fixture.saveUser()
                val groupMemberId = fixture.joinGroup(fixture.saveGroup(), userId)
                repeat(10) { fixture.saveVerification(fixture.savePromise(groupMemberId, monday.minusDays(7), monday.plusDays(6))) }

                // 회원과 오늘의 공약을 한 번씩 읽는다. 완료 여부도 공약과 함께 읽는다. 탭별 건수 조회는 추가하지 않는다.
                entityManager.countStatements { getData("/api/v1/home/today-promises", userId).path("promises").size() shouldBe 10 } shouldBe 2L
                entityManager.countStatements { getData("/api/v1/home/today-promises?status=COMPLETED", userId).path("promises").size() shouldBe 10 } shouldBe 2L
                entityManager.countStatements { getData("/api/v1/home/today-promises?status=PENDING", userId).path("promises").size() shouldBe 0 } shouldBe 2L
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
                entityManager.countStatements { getData("/api/v1/home/onboarding", userId) } shouldBe 2L

                val groupMemberId = fixture.joinGroup(fixture.saveGroup(), userId)
                repeat(10) { fixture.savePromise(groupMemberId, monday, monday.plusDays(6)) }
                entityManager.countStatements { getData("/api/v1/home/onboarding", userId) } shouldBe 3L

                // 온보딩을 마친 회원은 회원만 읽는다.
                transaction.executeWithoutResult { entityManager.find(User::class.java, userId).completeOnboarding() }
                entityManager.countStatements { getData("/api/v1/home/onboarding", userId) } shouldBe 1L
            }
        }

        context("GET /api/v1/home/calendar") {
            val todayPath = "/api/v1/home/calendar?startDate=$today&endDate=$today"
            val weekdayPath = "/api/v1/home/calendar?startDate=$monday&endDate=${monday.plusDays(4)}"

            test("공약이 없으면 조회한 기간의 모든 날짜를 0으로 받는다") {
                val userId = fixture.saveUser()
                val response = getData(weeklyCalendarPath, userId)
                val days = response.path("days").values()

                response.properties().map { it.key }.toSet() shouldBe setOf("joinedDate", "days")
                days.first().properties().map { it.key }.toSet() shouldBe setOf("date", "achievementRate")
                days.map { it.path("date").asString() } shouldBe (0L..6L).map { monday.plusDays(it).toString() }
                days.map { it.path("achievementRate").asInt() } shouldBe List(7) { 0 }
            }

            test("가입일은 회원 시간대의 날짜이며 가입 전 기간을 조회해도 같은 값이다") {
                val seoulUserId = fixture.saveUser()
                val losAngelesUserId = fixture.saveUser(ZoneId.of("America/Los_Angeles"))

                // 같은 시각이 서울에서는 12월 14일 월요일 00:30이고 로스앤젤레스에서는 12월 13일 일요일 07:30이다.
                transaction.executeWithoutResult {
                    entityManager.createNativeQuery("update users set created_at = :createdAt where id in (:userIds)")
                        .setParameter("createdAt", Instant.parse("2026-12-13T15:30:00Z"))
                        .setParameter("userIds", listOf(seoulUserId, losAngelesUserId))
                        .executeUpdate()
                }

                val previousWeekPath = "/api/v1/home/calendar?startDate=${monday.minusDays(7)}&endDate=${monday.minusDays(1)}"
                for (path in listOf(weeklyCalendarPath, previousWeekPath)) {
                    getData(path, seoulUserId).path("joinedDate").asString() shouldBe "2026-12-14"
                    getData(path, losAngelesUserId).path("joinedDate").asString() shouldBe "2026-12-13"
                }
            }

            test("일 2회 공약과 주 3일 공약의 그날 달성률을 평균 내고 주 3일 공약은 인증한 날에만 넣는다") {
                val userId = fixture.saveUser()
                val groupMemberId = fixture.joinGroup(fixture.saveGroup(), userId)
                val twicePromise = fixture.savePromise(groupMemberId, monday, monday.plusDays(6), dailyTargetCount = 2)
                val weeklyPromise = fixture.savePromise(groupMemberId, monday, monday.plusDays(6), weeklyTargetDays = 3)

                // 월요일은 일 2회만 채우고, 화요일은 일 2회 중 1회와 주 3일을, 수요일은 일 2회 중 1회만, 목요일은 주 3일만 인증한다.
                repeat(2) { fixture.saveVerificationOn(twicePromise, monday) }
                fixture.saveVerificationOn(twicePromise, monday.plusDays(1))
                fixture.saveVerificationOn(weeklyPromise, monday.plusDays(1))
                fixture.saveVerificationOn(twicePromise, monday.plusDays(2))
                fixture.saveVerificationOn(weeklyPromise, monday.plusDays(3))

                val days = getData(weekdayPath, userId).path("days").values()

                days.map { it.path("date").asString() } shouldBe (0L..4L).map { monday.plusDays(it).toString() }
                days.map { it.path("achievementRate").asInt() } shouldBe listOf(100, 75, 50, 50, 0)
            }

            test("주 3일 하루 2회 공약은 인증한 날에만 하루 목표 대비 비율로 평균에 들어간다") {
                val userId = fixture.saveUser()
                val groupMemberId = fixture.joinGroup(fixture.saveGroup(), userId)
                val dailyPromise = fixture.savePromise(groupMemberId, monday, monday.plusDays(6))
                val weeklyPromise = fixture.savePromise(
                    groupMemberId,
                    monday,
                    monday.plusDays(6),
                    weeklyTargetDays = 3,
                    dailyTargetCount = 2,
                )

                // 매일 공약은 사흘 모두 100%다. 주간 공약은 월요일에 빠지고 화요일은 50%, 수요일은 100%로 반영된다.
                fixture.saveDailyVerifications(dailyPromise, monday, 3)
                fixture.saveVerificationOn(weeklyPromise, monday.plusDays(1))
                repeat(2) { fixture.saveVerificationOn(weeklyPromise, today) }

                val days = getData("/api/v1/home/calendar?startDate=$monday&endDate=$today", userId).path("days").values()

                days.map { it.path("achievementRate").asInt() } shouldBe listOf(100, 75, 100)
            }

            test("하루 목표를 넘겨 인증해도 100%이고 다른 공약의 달성률을 대신 채우지 않는다") {
                val userId = fixture.saveUser()
                val groupMemberId = fixture.joinGroup(fixture.saveGroup(), userId)
                val exceededPromise = fixture.savePromise(groupMemberId, monday, monday.plusDays(6))
                repeat(3) { fixture.saveVerification(exceededPromise) }

                val beforeAddingPromise = getData(todayPath, userId).path("days").values().single()
                beforeAddingPromise.path("date").asString() shouldBe today.toString()
                beforeAddingPromise.path("achievementRate").asInt() shouldBe 100

                // 하루 3회 공약을 한 번 인증하면 (100 + 33.3) / 2 = 66.7을 반올림한 67%다.
                fixture.saveVerification(fixture.savePromise(groupMemberId, monday, monday.plusDays(6), dailyTargetCount = 3))

                val afterAddingPromise = getData(todayPath, userId).path("days").values().single()
                afterAddingPromise.path("date").asString() shouldBe today.toString()
                afterAddingPromise.path("achievementRate").asInt() shouldBe 67
            }

            test("공약은 시작일부터 종료일까지만 평균에 넣는다") {
                val userId = fixture.saveUser()
                val groupMemberId = fixture.joinGroup(fixture.saveGroup(), userId)
                fixture.saveDailyVerifications(fixture.savePromise(groupMemberId, monday, monday.plusDays(6)), monday, 5)
                fixture.savePromise(groupMemberId, monday.plusDays(1), monday.plusDays(3))

                val days = getData(weekdayPath, userId).path("days").values()

                days.map { it.path("achievementRate").asInt() } shouldBe listOf(100, 50, 50, 50, 100)
            }

            test("달을 넘기는 31일까지 조회할 수 있고 시작일 전의 인증은 넣지 않는다") {
                val userId = fixture.saveUser()
                val promiseId = fixture.savePromise(fixture.joinGroup(fixture.saveGroup(), userId), monday, monday.plusDays(6))
                fixture.saveVerificationOn(promiseId, monday)

                val days = getData("/api/v1/home/calendar?startDate=2026-12-15&endDate=2027-01-14", userId).path("days").values()

                days.map { it.path("date").asString() } shouldBe (1L..31L).map { monday.plusDays(it).toString() }
                days.map { it.path("achievementRate").asInt() } shouldBe List(31) { 0 }
            }

            test("나간 모임, 삭제된 공약과 인증, 다른 회원의 공약은 넣지 않는다") {
                val userId = fixture.saveUser()
                val groupId = fixture.saveGroup()
                val groupMemberId = fixture.joinGroup(groupId, userId)

                // 하루 2회 중 남은 인증은 1회라 50%다. 빼야 할 인증이나 공약이 하나라도 들어가면 50%보다 커진다.
                val visiblePromise = fixture.savePromise(groupMemberId, monday, monday.plusDays(6), dailyTargetCount = 2)
                fixture.saveVerification(visiblePromise)
                fixture.softDelete(Verification::class.java, fixture.saveVerification(visiblePromise))

                val deletedPromise = fixture.savePromise(groupMemberId, monday, monday.plusDays(6))
                fixture.saveVerification(deletedPromise)
                fixture.softDelete(Promise::class.java, deletedPromise)
                fixture.saveVerification(fixture.savePromise(fixture.joinGroup(groupId, fixture.saveUser()), monday, monday.plusDays(6)))
                val leftGroupMemberId = fixture.joinGroup(fixture.saveGroup(), userId)
                fixture.saveVerification(fixture.savePromise(leftGroupMemberId, monday, monday.plusDays(6)))
                fixture.softDelete(GroupMember::class.java, leftGroupMemberId)

                val day = getData(todayPath, userId).path("days").values().single()
                day.path("date").asString() shouldBe today.toString()
                day.path("achievementRate").asInt() shouldBe 50
            }

            test("종료된 모임의 공약은 종료일 전날까지만 넣고 종료일부터는 진행 중인 공약으로만 계산한다") {
                val userId = fixture.saveUser()
                val endedGroupId = fixture.saveGroup()
                val endedGroupPromise = fixture.savePromise(fixture.joinGroup(endedGroupId, userId), monday, monday.plusDays(6), dailyTargetCount = 2)
                val ongoingPromise = fixture.savePromise(fixture.joinGroup(fixture.saveGroup(), userId), monday, monday.plusDays(6))
                fixture.saveDailyVerifications(endedGroupPromise, monday, 3)
                fixture.saveDailyVerifications(ongoingPromise, monday, 3)

                // 월~수 모두 (50 + 100) / 2다. 수요일에 모임이 끝나면 월, 화는 그대로이고 수요일은 진행 중인 공약의 100%만 남는다.
                val beforeEnd = getData(weeklyCalendarPath, userId).path("days").values()
                beforeEnd.map { it.path("achievementRate").asInt() } shouldBe listOf(75, 75, 75, 0, 0, 0, 0)

                fixture.endGroup(endedGroupId)

                val afterEnd = getData(weeklyCalendarPath, userId).path("days").values()
                afterEnd.map { it.path("achievementRate").asInt() } shouldBe listOf(75, 75, 100, 0, 0, 0, 0)

                // 기간 평균과 오늘 인증 현황에서는 종료된 모임의 공약을 계속 뺀다. 진행 중인 공약은 3 / 7로 43%다.
                getAverageAchievementRate(userId) shouldBe 43
                getData("/api/v1/home/today-verification", userId).path("verifiedPromiseCount").asInt() shouldBe 1
            }

            test("모임 종료일은 회원 시간대의 날짜로 정한다") {
                val seoulUserId = fixture.saveUser()
                val losAngelesUserId = fixture.saveUser(ZoneId.of("America/Los_Angeles"))
                val groupId = fixture.saveGroup()

                // 서울 수요일 정오에 끝난 모임은 로스앤젤레스에서 화요일에 끝난 것이다.
                for (userId in listOf(seoulUserId, losAngelesUserId)) {
                    fixture.saveDailyVerifications(fixture.savePromise(fixture.joinGroup(groupId, userId), monday, monday.plusDays(6)), monday.plusDays(1), 2)
                }
                fixture.endGroup(groupId)

                val path = "/api/v1/home/calendar?startDate=$monday&endDate=$today"
                val seoulDays = getData(path, seoulUserId).path("days").values()
                val losAngelesDays = getData(path, losAngelesUserId).path("days").values()

                seoulDays.map { it.path("achievementRate").asInt() } shouldBe listOf(0, 100, 0)
                losAngelesDays.map { it.path("achievementRate").asInt() } shouldBe listOf(100, 0, 0)
            }

            test("공약 수와 상관없이 SQL 세 번으로 읽는다") {
                val userId = fixture.saveUser()
                val groupMemberId = fixture.joinGroup(fixture.saveGroup(), userId)
                repeat(10) { fixture.saveVerification(fixture.savePromise(groupMemberId, monday, monday.plusDays(6))) }

                entityManager.countStatements {
                    val day = getData(todayPath, userId).path("days").values().single()
                    day.path("achievementRate").asInt() shouldBe 100
                } shouldBe 3L
            }

            test("기간이 31일을 넘거나 뒤집혔거나 날짜가 없으면 400으로 응답한다") {
                val userId = fixture.saveUser()

                for (period in listOf(
                    "startDate=2026-12-14&endDate=2027-01-14",
                    "startDate=2026-12-14&endDate=2026-12-13",
                    "startDate=2026-12-14",
                )) {
                    val response = performGet("/api/v1/home/calendar?$period", userId)

                    response.status shouldBe 400
                    jsonMapper.readTree(response.contentAsByteArray).path("code").asString() shouldBe "INVALID_INPUT"
                }
            }
        }

        test("모든 홈 조회는 로그인하지 않았거나 토큰의 회원이 없으면 401로 응답한다") {
            for (path in listOf(
                "/api/v1/home/today-verification",
                "/api/v1/home/average-achievements?startDate=2026-12-14&endDate=2026-12-20",
                weeklyCalendarPath,
                "/api/v1/home/today-promises",
                "/api/v1/home/onboarding",
            )) {
                for (userId in listOf(null, "0000000000000")) {
                    val response = performGet(path, userId)

                    response.status shouldBe 401
                    jsonMapper.readTree(response.contentAsByteArray).path("code").asString() shouldBe "UNAUTHORIZED"
                }
            }
        }
    }

    private fun performGet(
        path: String,
        userId: String?,
    ): MockHttpServletResponse {
        val request = get(path)
        userId?.let { request.with(jwt().jwt { jwt -> jwt.subject(it) }) }

        return mockMvc.perform(request).andReturn().response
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

    // 기간을 생략하면 이번 주를 조회한다.
    private fun getAverageAchievementRate(
        userId: String,
        startDate: LocalDate = monday,
        endDate: LocalDate = monday.plusDays(6),
    ): Int {
        return getData("/api/v1/home/average-achievements?startDate=$startDate&endDate=$endDate", userId).path("averageAchievementRate").asInt()
    }
}
