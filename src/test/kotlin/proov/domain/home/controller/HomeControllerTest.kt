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
import proov.global.exception.ErrorCode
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
                repeat(3) { fixture.saveVerification(threeTimesPromise, noon(today.minusDays(1))) }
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

        context("GET /api/v1/home/achievements") {
            test("공약이 없으면 평균 달성률 0을 받는다") {
                val response = getPeriodAchievement(fixture.saveUser())

                response.properties().map { it.key }.toSet() shouldBe setOf("averageAchievementRate")
                response.path("averageAchievementRate").asInt() shouldBe 0
            }

            test("달성률은 조회한 주의 목표와 인증으로만 계산한다") {
                val userId = fixture.saveUser()
                val lastMonday = monday.minusDays(7)

                // 4주 동안 매일이 목표다. 지난주에 7일, 이번 주에 월요일부터 수요일까지 3일 인증한다.
                val promiseId = fixture.savePromise(fixture.joinGroup(fixture.saveGroup(), userId), lastMonday, lastMonday.plusDays(27))
                createDailyVerifications(promiseId, lastMonday, 10)

                // 지난주는 7 / 7로 100%다. 공약 전체 목표 28회로 나누면 25%가 된다.
                val lastWeek = getPeriodAchievement(userId, lastMonday, monday.minusDays(1))
                lastWeek.path("averageAchievementRate").asInt() shouldBe 100

                // 이번 주는 지난주 인증을 넣지 않고 3 / 7로 43%다.
                val thisWeek = getPeriodAchievement(userId)
                thisWeek.path("averageAchievementRate").asInt() shouldBe 43

                // 두 주를 함께 조회하면 10 / 14로 71%다.
                getPeriodAchievement(userId, lastMonday, monday.plusDays(6)).path("averageAchievementRate").asInt() shouldBe 71
            }

            test("API 문서에 시작일과 종료일을 필수로 표시한다") {
                val response = mockMvc.perform(get("/v3/api-docs")).andReturn().response
                val parameters = jsonMapper.readTree(response.contentAsByteArray).path("paths").path("/api/v1/home/achievements").path("get").path("parameters").values()

                parameters.associate { it.path("name").asString() to it.path("required").asBoolean() } shouldBe mapOf("startDate" to true, "endDate" to true)
            }

            test("시작일과 종료일이 같으면 그 하루만 조회하고 31일까지 조회할 수 있다") {
                val userId = fixture.saveUser()
                val promiseId = fixture.savePromise(fixture.joinGroup(fixture.saveGroup(), userId), monday, monday.plusDays(6))
                fixture.saveVerification(promiseId)

                // 7일 중 오늘 하루만 인증했다. 오늘만 조회하면 1 / 1, 31일을 조회하면 1 / 7이다.
                getPeriodAchievement(userId, today, today).path("averageAchievementRate").asInt() shouldBe 100
                getPeriodAchievement(userId, monday, monday.plusDays(30)).path("averageAchievementRate").asInt() shouldBe 14
            }

            test("잘못된 기간은 400으로 응답하고 이유를 알려 준다") {
                val userId = fixture.saveUser()

                for ((startDate, endDate, expectedMessage) in listOf(
                    Triple("2026-12-14", "2026-12-13", "시작일은 종료일보다 늦을 수 없습니다."),
                    Triple("2026-12-14", "2027-01-14", "조회 기간은 최대 31일입니다."),
                    Triple("2026-12-14", null, "종료일은 필수입니다."),
                    Triple(null, "2026-12-14", "시작일은 필수입니다."),
                    Triple("2026-12-14", "20261220", "올바른 형식이 아닙니다."),
                )) {
                    val response = performGet("/api/v1/home/achievements", userId, "startDate" to startDate, "endDate" to endDate)

                    assertError(response, ErrorCode.INVALID_INPUT)
                    jsonMapper.readTree(response.contentAsByteArray).path("errors").values().map { it.asString() } shouldBe listOf(expectedMessage)
                }
            }

            test("조회 기간에 걸치는 공약의 달성률만 평균해 반올림한다") {
                val userId = fixture.saveUser()
                val groupMemberId = fixture.joinGroup(fixture.saveGroup(), userId)

                // 지난주 일요일에 끝난 공약은 7일 모두 인증해 100%를 채웠어도, 다음 주 월요일에 시작하는 공약은 0%여도 평균에 넣지 않는다.
                val promiseEndedLastWeek = fixture.savePromise(groupMemberId, monday.minusDays(7), monday.minusDays(1))
                createDailyVerifications(promiseEndedLastWeek, monday.minusDays(7), 7)
                fixture.savePromise(groupMemberId, monday.plusDays(7), monday.plusDays(13))

                // 이번 주 월요일에 끝나는 공약은 이번 주에 걸친 월요일 하루가 목표이고 인증해서 100%, 이번 주 일요일에 시작하는 공약은 0%다.
                val promiseEndingOnMonday = fixture.savePromise(groupMemberId, monday.minusDays(6), monday)
                fixture.saveVerification(promiseEndingOnMonday, noon(monday))
                fixture.savePromise(groupMemberId, monday.plusDays(6), monday.plusDays(12))

                // 월요일부터 수요일까지 매일 인증한 공약은 100%다.
                val threeDayPromise = fixture.savePromise(groupMemberId, monday, monday.plusDays(2))
                createDailyVerifications(threeDayPromise, monday, 3)

                // (100 + 0 + 100) / 3 = 66.7을 반올림한다.
                getPeriodAchievement(userId).path("averageAchievementRate").asInt() shouldBe 67
            }

            test("주 3일 하루 2회 공약은 6일간 한 번씩 인증해도 주간 달성률이 50%다") {
                clock.reset(noon(monday.plusDays(5)))
                val userId = fixture.saveUser()
                val groupMemberId = fixture.joinGroup(fixture.saveGroup(), userId)
                val promiseId = fixture.savePromise(groupMemberId, monday, monday.plusDays(6), weeklyTargetDays = 3, dailyTargetCount = 2)

                // 인증한 날이 늘어도 상위 3일의 인증 수는 1, 1, 1로 같다.
                createDailyVerifications(promiseId, monday, 3)
                getPeriodAchievement(userId).path("averageAchievementRate").asInt() shouldBe 50
                createDailyVerifications(promiseId, monday.plusDays(3), 3)
                getPeriodAchievement(userId).path("averageAchievementRate").asInt() shouldBe 50
                getData("/api/v1/home/today-verification", userId).path("verifiedPromiseCount").asInt() shouldBe 0
            }

            test("나중에 하루 목표를 채운 날은 먼저 부분 달성한 날을 대신하고 다음 주와 섞이지 않는다") {
                val userId = fixture.saveUser()
                val groupMemberId = fixture.joinGroup(fixture.saveGroup(), userId)
                val sunday = monday.plusDays(6)
                val nextMonday = monday.plusWeeks(1)
                val promiseId = fixture.savePromise(groupMemberId, monday, monday.plusDays(13), weeklyTargetDays = 3, dailyTargetCount = 2)

                // 먼저 인증한 세 날은 1회씩이다. 일요일에 3회 인증하면 2, 1, 1로 4/6을 인정한다.
                createDailyVerifications(promiseId, monday, 3)
                repeat(3) { fixture.saveVerification(promiseId, noon(sunday)) }
                getPeriodAchievement(userId).path("averageAchievementRate").asInt() shouldBe 67

                // 다음 월요일부터는 별도 집계다. 두 주의 총합은 (4 + 2) / 12다.
                repeat(2) { fixture.saveVerification(promiseId, noon(nextMonday)) }
                val twoWeeks = getPeriodAchievement(userId, monday, nextMonday.plusDays(6))
                twoWeeks.path("averageAchievementRate").asInt() shouldBe 50
            }

            test("달성률에는 하루 목표 횟수까지만 넣고 목표를 넘겨도 100을 넘지 않는다") {
                val userId = fixture.saveUser()
                val groupMemberId = fixture.joinGroup(fixture.saveGroup(), userId)

                // 주 3일이 목표라 이번 주 목표는 3회다. 월요일에 12회를 인증해도 하루 목표 1회만 넣어 1 / 3로 33%다.
                val promiseId = fixture.savePromise(groupMemberId, monday, monday.plusDays(27), weeklyTargetDays = 3)
                repeat(12) { fixture.saveVerification(promiseId, noon(monday)) }

                getPeriodAchievement(userId).path("averageAchievementRate").asInt() shouldBe 33

                // 3일 동안 하루 1회가 목표인 공약은 매일 2회씩 인증해도 3 / 3으로 100%다. (33 + 100) / 2 = 66.5를 반올림한다.
                val overAchievedPromise = fixture.savePromise(groupMemberId, monday, monday.plusDays(2))
                repeat(2) { createDailyVerifications(overAchievedPromise, monday, 3) }

                getPeriodAchievement(userId).path("averageAchievementRate").asInt() shouldBe 67
            }

            test("한 주에는 그 주 목표까지만 넣고 공약이 이틀만 걸친 주는 이틀을 목표로 한다") {
                val userId = fixture.saveUser()

                // 지난주 수요일(12-09)부터 4주 동안 주 3일, 하루 1회 공약이다. 마지막 주는 월요일(1-4)과 화요일(1-5) 이틀만 걸친다.
                val lastMonday = monday.minusDays(7)
                val lastWednesday = monday.minusDays(5)
                val finalMonday = monday.plusDays(21)
                val promiseId = fixture.savePromise(fixture.joinGroup(fixture.saveGroup(), userId), lastWednesday, lastWednesday.plusDays(27), weeklyTargetDays = 3)

                // 지난주 수요일부터 이번 주 화요일까지 7일과 마지막 주 월요일에 인증한다.
                createDailyVerifications(promiseId, lastWednesday, 7)
                fixture.saveVerification(promiseId, noon(finalMonday))

                // 지난주는 5일을 인증해도 주간 목표 3회만 넣어 100%, 이번 주는 2 / 3로 67%, 마지막 주는 1 / 2로 50%다.
                getPeriodAchievement(userId, lastMonday, lastMonday.plusDays(6)).path("averageAchievementRate").asInt() shouldBe 100
                getPeriodAchievement(userId).path("averageAchievementRate").asInt() shouldBe 67
                getPeriodAchievement(userId, finalMonday, finalMonday.plusDays(6)).path("averageAchievementRate").asInt() shouldBe 50

                // 두 주를 함께 조회하면 지난주에 넘긴 이틀을 이번 주에 옮겨 넣지 않아 5 / 6으로 83%다.
                getPeriodAchievement(userId, lastMonday, monday.plusDays(6)).path("averageAchievementRate").asInt() shouldBe 83
            }

            test("종료된 모임, 나간 모임, 삭제된 공약과 인증, 다른 회원의 공약은 달성률에서 뺀다") {
                val userId = fixture.saveUser()
                val friendId = fixture.saveUser()
                val groupId = fixture.saveGroup()
                val groupMemberId = fixture.joinGroup(groupId, userId)
                val promiseId = fixture.savePromise(groupMemberId, monday, monday.plusDays(6))
                fixture.saveVerification(promiseId)
                fixture.softDelete(Verification::class.java, fixture.saveVerification(promiseId, noon(monday)))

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
                getPeriodAchievement(userId).path("averageAchievementRate").asInt() shouldBe 14
            }

            test("공약 수와 상관없이 SQL 세 번으로 읽고 공약이 없으면 날짜별 인증 수를 읽지 않는다") {
                val userId = fixture.saveUser()
                val groupMemberId = fixture.joinGroup(fixture.saveGroup(), userId)
                repeat(10) { fixture.saveVerification(fixture.savePromise(groupMemberId, monday, monday.plusDays(6))) }

                // 회원, 공약, 날짜별 인증 수를 한 번씩 읽는다. 공약마다 7회 중 1회라 평균은 14%다.
                countStatements { getPeriodAchievement(userId).path("averageAchievementRate").asInt() shouldBe 14 } shouldBe 3L

                // 공약이 없으면 회원과 공약만 읽는다.
                val userWithoutPromiseId = fixture.saveUser()
                countStatements {
                    getPeriodAchievement(userWithoutPromiseId).path("averageAchievementRate").asInt() shouldBe 0
                } shouldBe 2L
            }

            test("로그인하지 않았거나 토큰의 회원이 없으면 401로 응답한다") {
                assertUnauthorized("/api/v1/home/achievements", "startDate" to "$monday", "endDate" to "${monday.plusDays(6)}")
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
        vararg queryParams: Pair<String, String?>,
    ) {
        for (userId in listOf(null, "0000000000000")) {
            assertError(performGet(path, userId, *queryParams), ErrorCode.UNAUTHORIZED)
        }
    }

    private fun performGet(
        path: String,
        userId: String?,
        vararg queryParams: Pair<String, String?>,
    ): MockHttpServletResponse {
        val builder = get(path)
        for ((name, value) in queryParams) {
            value?.let { builder.queryParam(name, it) }
        }
        if (userId != null) {
            builder.with(jwt().jwt { it.subject(userId) })
        }

        return mockMvc.perform(builder).andReturn().response
    }

    // 성공 응답의 data를 읽는다.
    private fun getData(
        path: String,
        userId: String,
        vararg queryParams: Pair<String, String?>,
    ): JsonNode {
        val response = performGet(path, userId, *queryParams)
        response.status shouldBe 200

        return jsonMapper.readTree(response.contentAsByteArray).path("data")
    }

    private fun assertError(
        response: MockHttpServletResponse,
        errorCode: ErrorCode,
    ) {
        response.status shouldBe errorCode.status.value()
        jsonMapper.readTree(response.contentAsByteArray).path("code").asString() shouldBe errorCode.code
    }

    private fun getPeriodAchievement(
        userId: String,
        startDate: LocalDate = monday,
        endDate: LocalDate = monday.plusDays(6),
    ): JsonNode {
        return getData("/api/v1/home/achievements", userId, "startDate" to startDate.toString(), "endDate" to endDate.toString())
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

    // 첫날부터 하루에 한 번씩 이어서 인증한다. 같은 날 인증은 하루 목표까지만 달성률에 넣으므로 진행을 쌓을 때는 날짜를 나눈다.
    private fun createDailyVerifications(
        promiseId: String,
        firstDay: LocalDate,
        dayCount: Int,
    ) {
        repeat(dayCount) { day ->
            val verifiedAt = noon(firstDay.plusDays(day.toLong()))
            fixture.saveVerification(promiseId, verifiedAt)
        }
    }

    private fun noon(
        date: LocalDate,
    ): Instant {
        return date.atTime(12, 0).atZone(seoul).toInstant()
    }
}
