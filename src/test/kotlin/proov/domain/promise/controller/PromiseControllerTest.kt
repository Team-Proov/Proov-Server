package proov.domain.promise.controller

import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import jakarta.persistence.EntityManagerFactory
import org.hibernate.SessionFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.transaction.support.TransactionTemplate
import proov.common.IntegrationSpec
import proov.config.AdjustableClock
import proov.config.AdjustableClockConfig
import proov.domain.cheer.enums.CheerType
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.promise.dto.request.CreatePromiseRequest
import proov.domain.promise.dto.request.UpdatePromiseRequest
import proov.domain.promise.entity.Promise
import proov.domain.promise.enums.VerificationMethod
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.verification.entity.Verification
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import proov.fixtures.groupFixture
import proov.fixtures.groupMemberFixture
import proov.fixtures.promiseFixture
import proov.fixtures.userFixture
import proov.fixtures.verificationCheerFixture
import proov.fixtures.verificationFixture

@ApplyExtension(SpringExtension::class)
@Import(AdjustableClockConfig::class)
class PromiseControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val transaction: TransactionTemplate,
    @Autowired private val entityManager: EntityManager,
    @Autowired private val entityManagerFactory: EntityManagerFactory,
    @Autowired private val database: JdbcTemplate,
    @Autowired private val clock: AdjustableClock,
) : IntegrationSpec() {
    private val today get() = clock.instant().atZone(ZoneId.of("Asia/Seoul")).toLocalDate()
    private val basePath = "/api/v1/promises"
    private val detailTimeZone = ZoneId.of("Asia/Seoul")
    private val detailReferenceDate = LocalDate.of(2026, 12, 12)
    private var detailGroupSequence = 0

    init {
        beforeEach {
            detailGroupSequence = 0
            clock.reset(Instant.parse("2026-12-12T03:00:00Z"))
        }

        test("생성 완료 화면에 정리한 제목과 모임 이름, 실제 저장한 설정을 반환한다") {
            val owner = account("owner")
            val groupId = group("ABC12345", owner)
            val response = call(HttpMethod.POST, basePath, owner.id, createRequest(groupId))
            response.status shouldBe 201
            val saved = data(response)
            saved.path("groupId").asString() shouldBe groupId
            saved.path("groupName").asString() shouldBe "책 읽는 모임"
            saved.path("promiseTitle").asString() shouldBe "책 읽기"
            saved.path("startsOn").asString() shouldBe today.toString()
            saved.path("endsOn").asString() shouldBe today.plusDays(27).toString()
            saved.path("remainingRevisionCount").asInt() shouldBe 3
            saved.has("reminderEnabled") shouldBe false
            saved.has("photoUrl") shouldBe false

            val id = saved.path("promiseId").asString()
            val createdAt = database.queryForObject("select created_at from promises where id = ?", Instant::class.java, id)
            (createdAt != null) shouldBe true
        }

        test("클라이언트가 계산한 1, 2, 4, 8주 기간을 날짜 값 그대로 저장한다") {
            val owner = account("owner")
            val groupId = group("ABC12345", owner)
            for (weeks in listOf(1, 2, 4, 8)) {
                val saved = data(call(HttpMethod.POST, basePath, owner.id, createRequest(groupId).copy(endsOn = today.plusWeeks(weeks.toLong()).minusDays(1))))
                saved.path("startsOn").asString() shouldBe today.toString()
                saved.path("endsOn").asString() shouldBe today.plusWeeks(weeks.toLong()).minusDays(1).toString()
            }
            call(HttpMethod.POST, basePath, owner.id, createRequest(groupId).copy(endsOn = today.plusDays(20))).status shouldBe 201
        }

        test("주간 목표를 첫 주에 채울 수 없으면 시작일과 종료일을 다음 월요일로 함께 옮긴다") {
            clock.reset(Instant.parse("2026-12-13T03:00:00Z"))
            val owner = account("owner")
            val groupId = group("ABC12345", owner)
            val saved = data(call(HttpMethod.POST, basePath, owner.id, createRequest(groupId).copy(weeklyTargetDays = 3)))
            saved.path("startsOn").asString() shouldBe "2026-12-14"
            saved.path("endsOn").asString() shouldBe "2027-01-10"
        }

        test("자정 이후에도 받은 날짜를 사용하고 이미 지난 시작일은 거절한다") {
            clock.reset(Instant.parse("2026-12-12T14:59:59Z"))
            val owner = account("owner")
            val groupId = group("ABC12345", owner)
            val oldDate = today
            clock.advance(Duration.ofSeconds(2))
            val saved = data(call(HttpMethod.POST, basePath, owner.id, createRequest(groupId)))
            saved.path("startsOn").asString() shouldBe "2026-12-13"
            val stale = createRequest(groupId).copy(startsOn = oldDate, endsOn = oldDate.plusDays(6))
            code(call(HttpMethod.POST, basePath, owner.id, stale)) shouldBe "PROMISE_START_DATE_INVALID"
        }

        test("받은 날짜는 시간대 변환 없이 달력 날짜 그대로 저장한다") {
            val owner = account("owner", ZoneId.of("America/Los_Angeles"))
            val groupId = group("ABC12345", owner)
            val saved = data(call(HttpMethod.POST, basePath, owner.id, createRequest(groupId).copy(dailyTargetCount = 2, endsOn = today.plusDays(6))))
            saved.path("startsOn").asString() shouldBe "2026-12-12"
        }

        test("같은 UTC 시각에도 회원 현지 날짜로 지난 시작일인지 검사한다") {
            clock.reset(Instant.parse("2026-12-12T16:00:00Z"))
            val westernMember = account("western", ZoneId.of("America/Los_Angeles"))
            val easternMember = account("eastern", ZoneId.of("Asia/Seoul"))
            val groupId = group("ABC12345", westernMember, easternMember)
            val westernDate = LocalDate.of(2026, 12, 12)
            val request = createRequest(groupId).copy(startsOn = westernDate, endsOn = westernDate.plusDays(6))

            val saved = createPromise(westernMember.id, request)
            saved.path("startsOn").asString() shouldBe "2026-12-12"
            code(call(HttpMethod.POST, basePath, easternMember.id, request)) shouldBe "PROMISE_START_DATE_INVALID"
            createPromise(easternMember.id, createRequest(groupId)).path("startsOn").asString() shouldBe "2026-12-13"
        }

        test("목표 범위를 벗어나면 클라이언트가 구분할 수 있는 오류를 반환한다") {
            val owner = account("owner")
            val groupId = group("ABC12345", owner)
            for ((weeklyDays, dailyCount) in listOf(0 to 1, 8 to 1, 7 to 0, 7 to 11)) {
                val invalid = createRequest(groupId).copy(weeklyTargetDays = weeklyDays, dailyTargetCount = dailyCount)
                val response = call(HttpMethod.POST, basePath, owner.id, invalid)
                response.status shouldBe 400
                code(response) shouldBe "PROMISE_TARGET_INVALID"
            }
            call(HttpMethod.POST, basePath, owner.id, createRequest(groupId).copy(dailyTargetCount = 10)).status shouldBe 201
        }

        test("매일 최소 3일과 주간 최소 7일, 최대 84일, 시작일 30일 경계를 검사한다") {
            val owner = account("owner")
            val groupId = group("ABC12345", owner)
            val original = createRequest(groupId).copy(startsOn = today)
            call(HttpMethod.POST, basePath, owner.id, original.copy(endsOn = today.plusDays(2))).status shouldBe 201
            call(HttpMethod.POST, basePath, owner.id, original.copy(endsOn = today.plusDays(83))).status shouldBe 201
            for (end in listOf(today.plusDays(1), today.plusDays(84), today.minusDays(1))) {
                code(call(HttpMethod.POST, basePath, owner.id, original.copy(endsOn = end))) shouldBe "PROMISE_PERIOD_INVALID"
            }
            code(call(HttpMethod.POST, basePath, owner.id, original.copy(weeklyTargetDays = 3, endsOn = today.plusDays(5)))) shouldBe "PROMISE_PERIOD_INVALID"
            call(HttpMethod.POST, basePath, owner.id, original.copy(startsOn = today.plusDays(30), endsOn = today.plusDays(57))).status shouldBe 201
            for (start in listOf(today.minusDays(1), today.plusDays(31), LocalDate.MAX)) {
                code(call(HttpMethod.POST, basePath, owner.id, original.copy(startsOn = start))) shouldBe "PROMISE_START_DATE_INVALID"
            }
        }

        test("생성 요청은 클라이언트가 정한 시작일과 종료일을 모두 받는다") {
            val owner = account("owner")
            val groupId = group("ABC12345", owner)
            val body = mapOf(
                "groupId" to groupId,
                "title" to "책 읽기",
                "weeklyTargetDays" to 7,
                "dailyTargetCount" to 1,
                "verificationMethods" to listOf("TEXT"),
            )
            call(HttpMethod.POST, basePath, owner.id, body + ("startsOn" to today.toString())).status shouldBe 400
            call(HttpMethod.POST, basePath, owner.id, body + ("endsOn" to today.plusDays(6).toString())).status shouldBe 400
        }

        test("수정은 최초 시작일을 고정하고 그 날짜부터 최대 84일까지만 허용한다") {
            val owner = account("owner")
            val created = createPromise(owner.id, createRequest(group("ABC12345", owner)))
            val id = created.path("promiseId").asString()
            val request = updateRequest(created)
            call(HttpMethod.PUT, "$basePath/$id", owner.id, request.copy(endsOn = today.plusDays(83))).status shouldBe 200
            code(call(HttpMethod.PUT, "$basePath/$id", owner.id, request.copy(endsOn = today.plusDays(84)))) shouldBe "PROMISE_PERIOD_INVALID"
            for (start in listOf(today.minusDays(1), today.plusDays(1), today.plusDays(31))) {
                code(call(HttpMethod.PUT, "$basePath/$id", owner.id, request.copy(startsOn = start))) shouldBe "PROMISE_START_DATE_IMMUTABLE"
            }
            database.queryForObject("select starts_on from promises where id = ?", LocalDate::class.java, id) shouldBe today
            database.queryForObject("select revision_count from promises where id = ?", Int::class.java, id) shouldBe 1
        }

        test("수정할 때는 주간 목표를 바꾸더라도 최초 시작일을 다음 주로 보정하지 않는다") {
            val owner = account("owner")
            val start = today.plusDays(1)
            val created = createPromise(owner.id, createRequest(group("ABC12345", owner)).copy(startsOn = start, endsOn = start.plusDays(27)))
            val id = created.path("promiseId").asString()
            val response = call(HttpMethod.PUT, "$basePath/$id", owner.id, updateRequest(created).copy(weeklyTargetDays = 3))

            response.status shouldBe 200
            data(response).path("startsOn").asString() shouldBe start.toString()
            data(response).path("endsOn").asString() shouldBe start.plusDays(27).toString()
        }

        test("생성 시 보정된 실제 시작일이 수정 시 고정 시작일과 84일 상한의 기준이 된다") {
            clock.reset(Instant.parse("2026-12-13T03:00:00Z"))
            val owner = account("owner")
            val created = createPromise(owner.id, createRequest(group("ABC12345", owner)).copy(weeklyTargetDays = 3))
            val id = created.path("promiseId").asString()
            val actualStart = LocalDate.parse(created.path("startsOn").asString())

            actualStart shouldBe LocalDate.of(2026, 12, 14)
            val saved = data(call(HttpMethod.PUT, "$basePath/$id", owner.id, updateRequest(created).copy(endsOn = actualStart.plusDays(83))))
            saved.path("startsOn").asString() shouldBe actualStart.toString()
            saved.path("endsOn").asString() shouldBe actualStart.plusDays(83).toString()
            code(call(HttpMethod.PUT, "$basePath/$id", owner.id, updateRequest(created).copy(endsOn = actualStart.plusDays(84)))) shouldBe "PROMISE_PERIOD_INVALID"
        }

        test("3주 차 수정은 종료일을 첫 주로 줄일 수 없고 최대 종료일도 수정한 날부터 다시 계산하지 않는다") {
            val owner = account("owner")
            val created = createPromise(owner.id, createRequest(group("ABC12345", owner)))
            val id = created.path("promiseId").asString()
            val originalStart = LocalDate.parse(created.path("startsOn").asString())
            clock.advance(Duration.ofDays(21))

            val past = call(HttpMethod.PUT, "$basePath/$id", owner.id, updateRequest(created).copy(title = "실패할 변경", endsOn = originalStart.plusDays(6)))
            past.status shouldBe 400
            code(past) shouldBe "PROMISE_END_DATE_PASSED"
            database.queryForObject("select revision_count from promises where id = ?", Int::class.java, id) shouldBe 0
            database.queryForObject("select title from promises where id = ?", String::class.java, id) shouldBe "책 읽기"

            call(HttpMethod.PUT, "$basePath/$id", owner.id, updateRequest(created).copy(endsOn = today)).status shouldBe 200
            call(HttpMethod.PUT, "$basePath/$id", owner.id, updateRequest(created).copy(endsOn = originalStart.plusDays(83))).status shouldBe 200
            code(call(HttpMethod.PUT, "$basePath/$id", owner.id, updateRequest(created).copy(endsOn = originalStart.plusDays(84)))) shouldBe "PROMISE_PERIOD_INVALID"
        }

        test("종료일을 과거로 바꾸는지도 같은 UTC 시각의 회원 현지 날짜로 판단한다") {
            clock.reset(Instant.parse("2026-12-01T03:00:00Z"))
            val westernMember = account("western", ZoneId.of("America/Los_Angeles"))
            val easternMember = account("eastern", ZoneId.of("Asia/Seoul"))
            val groupId = group("ABC12345", westernMember, easternMember)
            val westernPromise = createPromise(westernMember.id, createRequest(groupId))
            val easternPromise = createPromise(easternMember.id, createRequest(groupId))
            clock.reset(Instant.parse("2026-12-12T16:00:00Z"))
            val requestedEnd = LocalDate.of(2026, 12, 12)

            call(HttpMethod.PUT, "$basePath/${westernPromise.path("promiseId").asString()}", westernMember.id, updateRequest(westernPromise).copy(endsOn = requestedEnd)).status shouldBe 200
            val response = call(HttpMethod.PUT, "$basePath/${easternPromise.path("promiseId").asString()}", easternMember.id, updateRequest(easternPromise).copy(endsOn = requestedEnd))
            response.status shouldBe 400
            code(response) shouldBe "PROMISE_END_DATE_PASSED"
        }

        test("인증 방식은 하나 이상 선택하며 사진 선택값만 저장하고 업로드는 처리하지 않는다") {
            val owner = account("owner")
            val groupId = group("ABC12345", owner)
            call(HttpMethod.POST, basePath, owner.id, createRequest(groupId).copy(verificationMethods = emptySet())).status shouldBe 400
            for (methods in listOf(setOf(VerificationMethod.TEXT), setOf(VerificationMethod.PHOTO), VerificationMethod.entries.toSet())) {
                val saved = data(call(HttpMethod.POST, basePath, owner.id, createRequest(groupId).copy(verificationMethods = methods)))
                saved.path("verificationMethods").values().map { it.asString() }.toSet() shouldBe methods.map { it.name }.toSet()
            }
        }

        test("공약 제목은 공통 이름 정책을 적용하고 API 원문 길이 제한은 저장 값 검증과 분리한다") {
            val owner = account("owner")
            val groupId = group("ABC12345", owner)
            val valid = createRequest(groupId).copy(title = "  책   읽기 ♥ ")
            data(call(HttpMethod.POST, basePath, owner.id, valid)).path("promiseTitle").asString() shouldBe "책 읽기 ♥"
            for (title in listOf(" ", "가".repeat(16), "공약😀", "1\u20E3", "책\n읽기", " ".repeat(100) + "책")) {
                call(HttpMethod.POST, basePath, owner.id, valid.copy(title = title)).status shouldBe 400
            }
            // NFC에서 두 코드 포인트로 풀리는 결합 문자도 원문 100단위와 저장 120포인트를 따로 검사한다.
            val storageBoundary = "a" + "\u0344".repeat(60)
            call(HttpMethod.POST, basePath, owner.id, valid.copy(title = storageBoundary)).status shouldBe 201
            call(HttpMethod.POST, basePath, owner.id, valid.copy(title = storageBoundary + "\u0344")).status shouldBe 400
        }

        test("모든 공약 API는 인증을 요구하고 토큰 subject에 해당하는 회원이 없으면 거절한다") {
            val owner = account("owner")
            val groupId = group("ABC12345", owner)
            val created = createPromise(owner.id, createRequest(groupId))
            val id = created.path("promiseId").asString()
            val routes = listOf(
                Triple(HttpMethod.POST, basePath, createRequest(groupId)),
                Triple(HttpMethod.PUT, "$basePath/$id", updateRequest(created)),
                Triple(HttpMethod.DELETE, "$basePath/$id", null),
            )
            for ((method, path, body) in routes) {
                call(method, path, null, body).status shouldBe 401
                call(method, path, "missing-user", body).status shouldBe 401
            }
        }

        test("참여 중인 모임에 생성하고 작성자만 수정과 삭제를 요청한다") {
            val owner = account("owner")
            val friend = account("friend")
            val guest = account("guest")
            val groupId = group("ABC12345", owner, friend)
            call(HttpMethod.POST, basePath, guest.id, createRequest(groupId)).status shouldBe 403
            val created = createPromise(owner.id, createRequest(groupId))
            val id = created.path("promiseId").asString()
            call(HttpMethod.PUT, "$basePath/$id", friend.id, updateRequest(created)).status shouldBe 403
            call(HttpMethod.DELETE, "$basePath/$id", friend.id).status shouldBe 403
            // ID의 TSID 형식은 별도 검증하지 않고 존재하지 않는 공약으로 응답한다.
            code(call(HttpMethod.PUT, "$basePath/not-tsid", owner.id, updateRequest(created))) shouldBe "PROMISE_NOT_FOUND"
            code(call(HttpMethod.POST, basePath, owner.id, createRequest("missing-group"))) shouldBe "GROUP_NOT_FOUND"
        }

        test("수정한 설정과 남은 횟수를 응답하고 이전 인증을 보존한다") {
            val owner = account("owner")
            val groupId = group("ABC12345", owner)
            val created = createPromise(owner.id, createRequest(groupId))
            val id = created.path("promiseId").asString()
            verification(id)
            val update = updateRequest(created).copy(title = "새 목표", dailyTargetCount = 3, verificationMethods = VerificationMethod.entries.toSet())
            val response = call(HttpMethod.PUT, "$basePath/$id", owner.id, update)
            response.status shouldBe 200
            data(response).path("remainingRevisionCount").asInt() shouldBe 2
            val detail = data(response)
            detail.path("promiseTitle").asString() shouldBe "새 목표"
            detail.path("groupId").asString() shouldBe groupId
            detail.path("dailyTargetCount").asInt() shouldBe 3
            activeCount("verifications", id) shouldBe 1L
            detail.path("revisionCount").asInt() shouldBe 1
        }

        test("같은 설정의 재요청은 세 번 수정한 뒤에도 횟수를 다시 사용하지 않는다") {
            val owner = account("owner")
            val created = createPromise(owner.id, createRequest(group("ABC12345", owner)))
            val id = created.path("promiseId").asString()
            for (attempt in 1..3) {
                data(call(HttpMethod.PUT, "$basePath/$id", owner.id, updateRequest(created).copy(title = "변경 $attempt"))).path("revisionCount").asInt() shouldBe attempt
            }
            val same = call(HttpMethod.PUT, "$basePath/$id", owner.id, updateRequest(created).copy(title = "  변경   3 "))
            same.status shouldBe 200
            data(same).path("remainingRevisionCount").asInt() shouldBe 0
            code(call(HttpMethod.PUT, "$basePath/$id", owner.id, updateRequest(created).copy(title = "네 번째 변경"))) shouldBe "PROMISE_REVISION_LIMIT"
        }

        test("같은 설정을 재전송하면 종료일이 지난 뒤에도 수정 횟수를 추가 사용하지 않는다") {
            val owner = account("owner")
            val created = createPromise(owner.id, createRequest(group("ABC12345", owner)))
            val id = created.path("promiseId").asString()
            val update = updateRequest(created).copy(title = "변경한 목표")
            call(HttpMethod.PUT, "$basePath/$id", owner.id, update).status shouldBe 200
            clock.advance(Duration.ofDays(28))

            val response = call(HttpMethod.PUT, "$basePath/$id", owner.id, update)
            response.status shouldBe 200
            data(response).path("revisionCount").asInt() shouldBe 1
            data(response).path("startsOn").asString() shouldBe created.path("startsOn").asString()
        }

        test("동시에 서로 다른 수정을 보내도 세 번만 적용한다") {
            val owner = account("owner")
            val created = createPromise(owner.id, createRequest(group("ABC12345", owner)))
            val id = created.path("promiseId").asString()
            val executor = Executors.newFixedThreadPool(5)
            try {
                val responses = executor.invokeAll((1..5).map { attempt ->
                    Callable { call(HttpMethod.PUT, "$basePath/$id", owner.id, updateRequest(created).copy(title = "변경 $attempt")) }
                }).map { it.get(15, TimeUnit.SECONDS) }
                responses.count { it.status == 200 } shouldBe 3
                responses.count { code(it) == "PROMISE_REVISION_LIMIT" } shouldBe 2
            } finally {
                executor.shutdownNow()
                executor.awaitTermination(15, TimeUnit.SECONDS) shouldBe true
            }
            database.queryForObject("select revision_count from promises where id = ?", Int::class.java, id) shouldBe 3
        }

        test("모임 잠금을 기다리는 동안 자정을 지나도 생성과 수정은 요청에 진입한 날짜로 판단한다") {
            clock.reset(Instant.parse("2026-12-01T03:00:00Z"))
            val owner = account("owner")
            val groupId = group("ABC12345", owner)
            val created = createPromise(owner.id, createRequest(groupId))
            val id = created.path("promiseId").asString()
            val executor = Executors.newSingleThreadExecutor()

            try {
                for (method in listOf(HttpMethod.POST, HttpMethod.PUT)) {
                    clock.reset(Instant.parse("2026-12-12T14:59:59Z"))
                    val requestDate = today
                    val body = if (method == HttpMethod.POST) createRequest(groupId) else updateRequest(created).copy(endsOn = requestDate)
                    val path = if (method == HttpMethod.POST) basePath else "$basePath/$id"
                    val pending = transaction.execute {
                        entityManager.createNativeQuery("select id from groups where id = :groupId for update")
                            .setParameter("groupId", groupId).singleResult
                        val response = executor.submit(Callable { call(method, path, owner.id, body) })
                        awaitBlockedRequest()
                        clock.advance(Duration.ofSeconds(2))
                        response
                    }!!

                    val response = pending.get(15, TimeUnit.SECONDS)
                    response.status shouldBe if (method == HttpMethod.POST) 201 else 200
                    val saved = data(response)
                    if (method == HttpMethod.POST) {
                        saved.path("startsOn").asString() shouldBe requestDate.toString()
                    } else {
                        saved.path("endsOn").asString() shouldBe requestDate.toString()
                    }
                }
            } finally {
                executor.shutdownNow()
                executor.awaitTermination(15, TimeUnit.SECONDS) shouldBe true
            }
        }

        test("공약 삭제는 인증과 응원을 함께 숨기고 다른 공약은 건드리지 않는다") {
            val owner = account("owner")
            val groupId = group("ABC12345", owner)
            val id = createPromise(owner.id, createRequest(groupId)).path("promiseId").asString()
            val otherId = createPromise(owner.id, createRequest(groupId)).path("promiseId").asString()
            val verificationId = verification(id, owner.id)
            verification(otherId)
            clock.advance(Duration.ofHours(23))
            val response = call(HttpMethod.DELETE, "$basePath/$id", owner.id)
            response.status shouldBe 200
            data(response).isNull shouldBe true
            activeCount("verifications", id) shouldBe 0L
            activeCount("cheers", id) shouldBe 0L
            activeCount("verifications", otherId) shouldBe 1L
            database.queryForObject("select deleted_at is not null from verifications where id = ?", Boolean::class.java, verificationId) shouldBe true
            call(HttpMethod.GET, "$basePath/$id/verifications/count", owner.id).status shouldBe 404
        }

        test("생성 후 하루가 지나도 삭제한 공약의 인증과 응원을 모두 숨긴다") {
            val owner = account("owner")
            val id = createPromise(owner.id, createRequest(group("ABC12345", owner))).path("promiseId").asString()
            verification(id, owner.id)
            clock.advance(Duration.ofHours(24))
            val response = call(HttpMethod.DELETE, "$basePath/$id", owner.id)
            response.status shouldBe 200
            data(response).isNull shouldBe true
            activeCount("verifications", id) shouldBe 0L
            activeCount("cheers", id) shouldBe 0L
            call(HttpMethod.GET, "$basePath/$id/verifications/count", owner.id).status shouldBe 404
            call(HttpMethod.DELETE, "$basePath/$id", owner.id).status shouldBe 404
        }

        test("오래된 공약도 인증과 응원을 모두 소프트 삭제하고 응답 데이터는 반환하지 않는다") {
            val owner = account("owner")
            val id = createPromise(owner.id, createRequest(group("ABC12345", owner))).path("promiseId").asString()
            verification(id, owner.id)
            clock.advance(Duration.ofDays(30))
            val response = call(HttpMethod.DELETE, "$basePath/$id", owner.id)
            response.status shouldBe 200
            data(response).isNull shouldBe true
            database.queryForObject("select deleted_at is not null from promises where id = ?", Boolean::class.java, id) shouldBe true
            for (table in listOf("verifications", "cheers")) {
                database.queryForObject("select deleted_at from $table where promise_id = ?", Instant::class.java, id) shouldBe clock.instant()
                activeCount(table, id) shouldBe 0L
            }
        }

        test("먼저 삭제한 인증과 응원은 공약을 삭제해도 처음 삭제한 시각을 유지한다") {
            val owner = account("owner")
            val id = createPromise(owner.id, createRequest(group("ABC12345", owner))).path("promiseId").asString()
            verification(id, owner.id)
            val firstDeletedAt = clock.instant()
            for (table in listOf("verifications", "cheers")) {
                database.update("update $table set deleted_at = ? where promise_id = ?", Timestamp.from(firstDeletedAt), id)
            }
            clock.advance(Duration.ofHours(1))

            call(HttpMethod.DELETE, "$basePath/$id", owner.id).status shouldBe 200

            for (table in listOf("verifications", "cheers")) {
                database.queryForObject("select deleted_at from $table where promise_id = ?", Instant::class.java, id) shouldBe firstDeletedAt
            }
        }

        test("아직 시작하지 않은 공약도 삭제할 수 있다") {
            val owner = account("owner")
            val id = createPromise(owner.id, createRequest(group("ABC12345", owner)).copy(startsOn = today.plusDays(30), endsOn = today.plusDays(57))).path("promiseId").asString()
            clock.advance(Duration.ofHours(25))
            call(HttpMethod.DELETE, "$basePath/$id", owner.id).status shouldBe 200
            database.queryForObject("select deleted_at is not null from promises where id = ?", Boolean::class.java, id) shouldBe true
        }

        test("종료된 모임에서는 생성과 수정을 거절하지만 작성자의 삭제는 허용한다") {
            val owner = account("owner")
            val groupId = group("ABC12345", owner)
            val created = createPromise(owner.id, createRequest(groupId))
            val id = created.path("promiseId").asString()
            transaction.executeWithoutResult { entityManager.find(Group::class.java, groupId).markAsEnded(clock.instant()) }
            code(call(HttpMethod.POST, basePath, owner.id, createRequest(groupId))) shouldBe "GROUP_ENDED"
            code(call(HttpMethod.PUT, "$basePath/$id", owner.id, updateRequest(created))) shouldBe "GROUP_ENDED"
            call(HttpMethod.DELETE, "$basePath/$id", owner.id).status shouldBe 200
        }
        test("공약 잠금을 기다린 삭제 요청도 잠금을 얻은 뒤 공약과 연결 기록을 함께 숨긴다") {
            val owner = account("owner")
            val id = createPromise(owner.id, createRequest(group("ABC12345", owner))).path("promiseId").asString()
            verification(id)
            val executor = Executors.newSingleThreadExecutor()
            try {
                val pending = transaction.execute {
                    entityManager.createNativeQuery("select id from promises where id = :promiseId for update")
                        .setParameter("promiseId", id).singleResult
                    val response = executor.submit(Callable { call(HttpMethod.DELETE, "$basePath/$id", owner.id) })
                    awaitBlockedRequest()
                    clock.advance(Duration.ofSeconds(2))
                    response
                }!!
                val response = pending.get(15, TimeUnit.SECONDS)
                response.status shouldBe 200
                database.queryForObject("select deleted_at is not null from promises where id = ?", Boolean::class.java, id) shouldBe true
                database.queryForObject("select deleted_at from verifications where promise_id = ?", Instant::class.java, id) shouldBe clock.instant()
                activeCount("verifications", id) shouldBe 0L
            } finally {
                executor.shutdownNow()
                executor.awaitTermination(15, TimeUnit.SECONDS) shouldBe true
            }
        }

        test("잘못된 수정은 설정과 수정 횟수를 바꾸지 않고 이미 시작한 기존 시작일은 유지할 수 있다") {
            val owner = account("owner")
            val created = createPromise(owner.id, createRequest(group("ABC12345", owner)))
            val id = created.path("promiseId").asString()
            val invalid = updateRequest(created).copy(title = "바뀌면 안 됨", dailyTargetCount = 11)
            code(call(HttpMethod.PUT, "$basePath/$id", owner.id, invalid)) shouldBe "PROMISE_TARGET_INVALID"
            database.queryForObject("select title from promises where id = ?", String::class.java, id) shouldBe "책 읽기"
            database.queryForObject("select revision_count from promises where id = ?", Int::class.java, id) shouldBe 0
            clock.advance(Duration.ofDays(2))
            val response = call(HttpMethod.PUT, "$basePath/$id", owner.id, updateRequest(created).copy(title = "시작한 공약 수정"))
            response.status shouldBe 200
            data(response).path("startsOn").asString() shouldBe created.path("startsOn").asString()
        }

        test("인증이 없는 공약도 별도 안내 API 없이 삭제할 수 있다") {
            val owner = account("owner")
            val id = createPromise(owner.id, createRequest(group("ABC12345", owner))).path("promiseId").asString()
            val response = call(HttpMethod.DELETE, "$basePath/$id", owner.id)
            response.status shouldBe 200
            data(response).isNull shouldBe true
        }

        test("동시 삭제는 한 번만 성공하고 연결 기록을 모두 숨긴다") {
            val owner = account("owner")
            val id = createPromise(owner.id, createRequest(group("ABC12345", owner))).path("promiseId").asString()
            verification(id)
            clock.advance(Duration.ofHours(24))
            val executor = Executors.newFixedThreadPool(2)
            try {
                val responses = executor.invokeAll((1..2).map {
                    Callable { call(HttpMethod.DELETE, "$basePath/$id", owner.id) }
                }).map { it.get(15, TimeUnit.SECONDS) }
                responses.map { it.status }.sorted() shouldBe listOf(200, 404)
                activeCount("verifications", id) shouldBe 0L
            } finally {
                executor.shutdownNow()
                executor.awaitTermination(15, TimeUnit.SECONDS) shouldBe true
            }
        }

        test("모임 행을 기다리는 생성과 수정 및 삭제가 참여 행을 먼저 잠그지 않는다") {
            val owner = account("owner")
            val groupId = group("ABC12345", owner)
            val created = createPromise(owner.id, createRequest(groupId))
            val id = created.path("promiseId").asString()
            val executor = Executors.newSingleThreadExecutor()
            try {
                for (method in listOf(HttpMethod.POST, HttpMethod.PUT, HttpMethod.DELETE)) {
                    val pending = transaction.execute {
                        entityManager.createNativeQuery("select id from groups where id = :groupId for update nowait")
                            .setParameter("groupId", groupId).singleResult
                        val response = executor.submit(Callable {
                            when (method) {
                                HttpMethod.POST -> call(method, basePath, owner.id, createRequest(groupId))
                                HttpMethod.PUT -> call(method, "$basePath/$id", owner.id, updateRequest(created).copy(title = "수정된 공약"))
                                else -> call(method, "$basePath/$id", owner.id)
                            }
                        })
                        awaitBlockedRequest()
                        entityManager.createNativeQuery("select id from group_members where group_id = :groupId and user_id = :userId for update nowait")
                            .setParameter("groupId", groupId).setParameter("userId", owner.id).singleResult
                        response
                    }!!
                    pending.get(15, TimeUnit.SECONDS).status shouldBe if (method == HttpMethod.POST) 201 else 200
                }
            } finally {
                executor.shutdownNow()
                executor.awaitTermination(15, TimeUnit.SECONDS) shouldBe true
            }
        }

        test("공약 상세 요약은 세 번, 정보는 인증 방식까지 네 번의 SQL로 인증 수와 무관하게 읽고 외부 회원은 집계 전에 거절한다") {
            val owner = account("owner")
            val outsider = account("outsider")
            val promiseId = createDetailPromise(createDetailGroup(owner), owner.id)
            repeat(30) { createDetailVerification(promiseId, clock.instant().minusSeconds(it.toLong())) }

            val statistics = entityManagerFactory.unwrap(SessionFactory::class.java).statistics
            statistics.isStatisticsEnabled = true
            try {
                statistics.clear()
                getPromiseSummary(owner.id, promiseId).path("verificationCount").asLong() shouldBe 30L
                statistics.prepareStatementCount shouldBe 3L

                statistics.clear()
                getPromiseInfo(owner.id, promiseId).path("todayVerificationCount").asLong() shouldBe 30L
                statistics.prepareStatementCount shouldBe 4L

                for (kind in listOf("summary", "info")) {
                    statistics.clear()
                    call(HttpMethod.GET, promiseDetailPath(promiseId, kind), outsider.id).status shouldBe 404
                    statistics.prepareStatementCount shouldBe 2L
                }
            } finally {
                statistics.isStatisticsEnabled = false
            }
        }

        context("공약 상세 요약·정보 조회 API") {
            test("작성자의 최신 설정과 남은 수정 횟수 및 빈 인증 지표를 반환한다") {
                val owner = account("owner")
                val groupId = createDetailGroup(owner)
                val promiseId = createDetailPromise(groupId, owner.id)

                val summary = getPromiseSummary(owner.id, promiseId)
                summary.properties().map { it.key }.toSet() shouldBe setOf(
                    "promiseId", "promiseTitle", "groupId", "groupName", "isMine", "endsOn", "isEnded",
                    "verificationCount", "targetVerificationCount", "achievementRate", "currentStreakDays", "remainingRevisionCount",
                )
                summary.path("promiseId").asString() shouldBe promiseId
                summary.path("promiseTitle").asString() shouldBe "책 읽기"
                summary.path("groupId").asString() shouldBe groupId
                summary.path("groupName").asString() shouldBe "책 읽는 모임"
                summary.path("isMine").asBoolean() shouldBe true
                summary.path("endsOn").asString() shouldBe "2027-01-08"
                summary.path("isEnded").asBoolean() shouldBe false
                summary.path("verificationCount").asLong() shouldBe 0L
                summary.path("targetVerificationCount").asLong() shouldBe 28L
                summary.path("achievementRate").asInt() shouldBe 0
                summary.path("currentStreakDays").asInt() shouldBe 0
                summary.path("remainingRevisionCount").asInt() shouldBe 3

                val info = getPromiseInfo(owner.id, promiseId)
                info.properties().map { it.key }.toSet() shouldBe setOf(
                    "promiseId", "ownerNickname", "verificationMethods", "startsOn", "endsOn", "weeklyTargetDays", "dailyTargetCount",
                    "todayVerificationCount", "thisWeekAchievedDays",
                )
                info.path("promiseId").asString() shouldBe promiseId
                info.path("ownerNickname").asString() shouldBe "owner"
                info.path("verificationMethods").values().map { it.asString() } shouldBe listOf("TEXT")
                info.path("startsOn").asString() shouldBe "2026-12-12"
                info.path("endsOn").asString() shouldBe "2027-01-08"
                info.path("weeklyTargetDays").asInt() shouldBe 7
                info.path("dailyTargetCount").asInt() shouldBe 1
                info.path("todayVerificationCount").asLong() shouldBe 0L
                info.path("thisWeekAchievedDays").asInt() shouldBe 0
            }

            test("같은 모임 친구는 요약만 조회할 수 있고(isMine은 false) 상세 정보는 403이며 종료된 모임의 공약도 계속 조회할 수 있다") {
                val owner = account("owner")
                val friend = account("friend")
                val groupId = createDetailGroup(owner, friend)
                val promiseId = createDetailPromise(groupId, owner.id)

                getPromiseSummary(friend.id, promiseId).path("isMine").asBoolean() shouldBe false
                getPromiseSummary(friend.id, promiseId).path("remainingRevisionCount").isNull shouldBe true
                getPromiseSummary(owner.id, promiseId).path("remainingRevisionCount").asInt() shouldBe 3
                val forbidden = call(HttpMethod.GET, promiseDetailPath(promiseId, "info"), friend.id)
                forbidden.status shouldBe 403
                jsonMapper.readTree(forbidden.contentAsByteArray).path("code").asString() shouldBe "FORBIDDEN"

                transaction.executeWithoutResult { entityManager.find(Group::class.java, groupId).markAsEnded(clock.instant()) }
                getPromiseSummary(friend.id, promiseId).path("promiseId").asString() shouldBe promiseId
                getPromiseInfo(owner.id, promiseId).path("promiseId").asString() shouldBe promiseId
            }

            test("종료일 다음 날부터 종료된 공약으로 응답하고 오늘은 조회한 회원이 아닌 작성자의 날짜로 판단한다") {
                val losAngeles = ZoneId.of("America/Los_Angeles")
                val owner = account("owner", losAngeles)
                val seoulFriend = account("friend")
                val promiseId = createDetailPromise(createDetailGroup(owner, seoulFriend), owner.id)

                // 서울은 이미 9일 낮이지만 작성자가 있는 로스앤젤레스는 아직 종료일인 8일 밤이다. 로스앤젤레스의 9일 0시는 08:00Z다.
                clock.reset(Instant.parse("2027-01-09T07:59:59Z"))
                for (viewerId in listOf(owner.id, seoulFriend.id)) {
                    getPromiseSummary(viewerId, promiseId).path("isEnded").asBoolean() shouldBe false
                }

                clock.reset(Instant.parse("2027-01-09T08:00:00Z"))
                for (viewerId in listOf(owner.id, seoulFriend.id)) {
                    val summary = getPromiseSummary(viewerId, promiseId)
                    summary.path("isEnded").asBoolean() shouldBe true
                    summary.path("endsOn").asString() shouldBe "2027-01-08"
                }
            }

            test("모임 외부 회원과 없는 공약은 같은 404로 응답한다") {
                val owner = account("owner")
                val outsider = account("outsider")
                val promiseId = createDetailPromise(createDetailGroup(owner), owner.id)
                for (kind in listOf("summary", "info")) {
                    for ((userId, id) in listOf(outsider.id to promiseId, owner.id to "missing-promise")) {
                        val response = call(HttpMethod.GET, promiseDetailPath(id, kind), userId)
                        response.status shouldBe 404
                        jsonMapper.readTree(response.contentAsByteArray).path("code").asString() shouldBe "PROMISE_NOT_FOUND"
                    }
                }
            }

            test("로그인하지 않았거나 JWT의 회원이 없으면 401로 응답한다") {
                for (kind in listOf("summary", "info")) {
                    call(HttpMethod.GET, promiseDetailPath("missing", kind), null).status shouldBe 401
                    call(HttpMethod.GET, promiseDetailPath("missing", kind), "missing-user").status shouldBe 401
                }
            }

            test("삭제한 공약과 현재 모임 참여를 종료한 회원에게는 상세를 노출하지 않는다") {
                val owner = account("owner")
                val friend = account("friend")
                val groupId = createDetailGroup(owner, friend)
                val promiseId = createDetailPromise(groupId, owner.id)
                transaction.executeWithoutResult { entityManager.remove(findDetailGroupMember(groupId, friend.id)) }
                call(HttpMethod.GET, promiseDetailPath(promiseId, "summary"), friend.id).status shouldBe 404
                transaction.executeWithoutResult { entityManager.remove(entityManager.find(Promise::class.java, promiseId)) }
                call(HttpMethod.GET, promiseDetailPath(promiseId, "info"), owner.id).status shouldBe 404
            }

            test("수정 전 인증도 누적하고 부분 주차의 목표와 현재 연속 인증 일수를 계산한다") {
                val owner = account("owner")
                val start = LocalDate.of(2026, 12, 5)
                val promiseId = createDetailPromise(createDetailGroup(owner), owner.id, start, start.plusDays(9), 2, 2)

                // 토요일 시작이라 주는 5~6일, 7~13일, 14일로 나뉘어 목표는 (2 + 2 + 1)일 × 2회 = 10회다.
                // 첫 주의 5, 6일과 이번 주의 10, 11일에 한 번씩 인증해 하루·주간 목표를 넘지 않으므로 4회를 모두 달성률에 넣어 4 / 10으로 40%다.
                // 같은 날 두 번 인증하면 아래 수정 뒤 하루 목표 1회까지만 넣으므로, 수정 전 인증이 그대로 쌓이는지 보려고 날을 나눈다.
                for (days in listOf(1L, 2L, 6L, 7L)) {
                    createDetailVerification(promiseId, detailReferenceDate.minusDays(days).atTime(12, 0).atZone(detailTimeZone).toInstant())
                }

                val detail = getPromiseDetail(owner.id, promiseId)
                detail.path("verificationCount").asLong() shouldBe 4L
                detail.path("targetVerificationCount").asLong() shouldBe 10L
                detail.path("achievementRate").asInt() shouldBe 40
                detail.path("currentStreakDays").asInt() shouldBe 2

                // 하루 목표를 1회로 줄여도 수정 전에 올린 인증 4회는 그대로 세고, 목표와 달성률만 새 설정으로 다시 계산한다.
                // 목표는 (2 + 2 + 1)일 × 1회 = 5회다. 새 설정의 상한(하루 1회, 주 2일)으로 세도 두 주에 이틀씩 한 번이라 4회를 모두 넣어 4 / 5로 80%다.
                transaction.executeWithoutResult {
                    val promise = entityManager.find(Promise::class.java, promiseId)
                    promise.revise(promise.title, 2, 1, start, start.plusDays(9), detailReferenceDate)
                }
                val revised = getPromiseDetail(owner.id, promiseId)
                revised.path("verificationCount").asLong() shouldBe 4L
                revised.path("targetVerificationCount").asLong() shouldBe 5L
                revised.path("achievementRate").asInt() shouldBe 80
                revised.path("remainingRevisionCount").asInt() shouldBe 2
            }

            test("연속 인증 일수의 오늘은 조회한 회원이 아닌 작성자의 시간대로 정하고 같은 날은 한 번만 센다") {
                val losAngeles = ZoneId.of("America/Los_Angeles")
                val owner = account("owner", losAngeles)
                val seoulFriend = account("friend")
                val promiseId = createDetailPromise(createDetailGroup(owner, seoulFriend), owner.id)

                // 서울은 12일 정오지만 작성자가 있는 로스앤젤레스는 11일 저녁이다. 로스앤젤레스의 10일 0시는 08:00Z다.
                createDetailVerification(promiseId, Instant.parse("2026-12-10T07:59:59Z"), losAngeles)
                createDetailVerification(promiseId, Instant.parse("2026-12-10T08:00:00Z"), losAngeles)
                createDetailVerification(promiseId, Instant.parse("2026-12-10T08:00:01Z"), losAngeles)

                // 조회한 친구의 서울 날짜를 오늘로 삼으면 어제인 11일에 인증이 없어 0일이 된다.
                for (viewerId in listOf(owner.id, seoulFriend.id)) {
                    val summary = getPromiseSummary(viewerId, promiseId)
                    summary.path("verificationCount").asLong() shouldBe 3L
                    summary.path("currentStreakDays").asInt() shouldBe 2
                }
            }

            test("작성자가 시간대를 옮겨도 지난 인증의 날짜를 다시 계산하지 않아 연속 인증 일수가 바뀌지 않는다") {
                val rome = ZoneId.of("Europe/Rome")
                val owner = account("owner", rome)
                val promiseId = createDetailPromise(createDetailGroup(owner), owner.id, detailReferenceDate.minusDays(7))

                // 로마에서 9일 밤과 11일 낮에 인증했다. 서울 시각으로 다시 나누면 10일과 11일이 되어 이틀 연속으로 보인다.
                createDetailVerification(promiseId, Instant.parse("2026-12-09T20:00:00Z"), rome)
                createDetailVerification(promiseId, Instant.parse("2026-12-11T10:00:00Z"), rome)
                getPromiseDetail(owner.id, promiseId).path("currentStreakDays").asInt() shouldBe 1

                transaction.executeWithoutResult { entityManager.find(User::class.java, owner.id).updateTimeZone(detailTimeZone) }
                val detail = getPromiseDetail(owner.id, promiseId)
                detail.path("currentStreakDays").asInt() shouldBe 1
                detail.path("verificationCount").asLong() shouldBe 2L
            }

            test("작성자가 날짜가 더 늦은 시간대로 옮겨도 연속 인증 일수와 이번 주 달성 일수가 줄지 않는다") {
                val owner = account("owner", detailTimeZone)
                val promiseId = createDetailPromise(createDetailGroup(owner), owner.id)
                for (days in listOf(0L, 1L)) {
                    createDetailVerification(promiseId, detailReferenceDate.minusDays(days).atStartOfDay(detailTimeZone).toInstant())
                }

                // 서울은 12일 정오이고, 옮겨 간 로스앤젤레스는 아직 11일 저녁이다.
                transaction.executeWithoutResult { entityManager.find(User::class.java, owner.id).updateTimeZone(ZoneId.of("America/Los_Angeles")) }

                val detail = getPromiseDetail(owner.id, promiseId)
                detail.path("currentStreakDays").asInt() shouldBe 2
                detail.path("thisWeekAchievedDays").asInt() shouldBe 2
                detail.path("todayVerificationCount").asLong() shouldBe 1L
            }

            test("시간대를 정하지 않은 작성자는 서울 자정으로 날짜를 나눈다") {
                // 서울은 12일 0시 30분이고 UTC는 아직 11일이다. 서버가 UTC로 오늘을 정하면 연속 일수와 오늘 인증 수가 달라진다.
                clock.reset(Instant.parse("2026-12-11T15:30:00Z"))
                val owner = account("owner")
                val promiseId = createDetailPromise(createDetailGroup(owner), owner.id)
                val seoulMidnight = detailReferenceDate.atStartOfDay(detailTimeZone).toInstant()
                createDetailVerification(promiseId, seoulMidnight.minusSeconds(1))
                createDetailVerification(promiseId, seoulMidnight)

                val detail = getPromiseDetail(owner.id, promiseId)
                detail.path("currentStreakDays").asInt() shouldBe 2
                detail.path("todayVerificationCount").asLong() shouldBe 1L
            }

            test("오늘 인증이 없어도 어제까지 이어진 일수는 유지하고 어제도 없으면 0으로 돌아간다") {
                val owner = account("owner")
                val promiseId = createDetailPromise(createDetailGroup(owner), owner.id, detailReferenceDate.minusDays(7))
                for (days in listOf(1L, 2L, 3L, 5L)) {
                    createDetailVerification(promiseId, detailReferenceDate.minusDays(days).atTime(12, 0).atZone(detailTimeZone).toInstant())
                }

                getPromiseDetail(owner.id, promiseId).path("currentStreakDays").asInt() shouldBe 3
                clock.advance(Duration.ofDays(1))
                val detail = getPromiseDetail(owner.id, promiseId)
                detail.path("currentStreakDays").asInt() shouldBe 0
                detail.path("verificationCount").asLong() shouldBe 4L
            }

            test("이번 주 달성 일수는 월요일부터 하루 목표를 채운 날만 센다") {
                val owner = account("owner")
                val monday = detailReferenceDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                val promiseId = createDetailPromise(createDetailGroup(owner), owner.id, monday.minusDays(7), monday.plusDays(20), 3, 2)

                // 지난주 일요일은 두 번 채웠어도 빼고, 이번 주 월요일은 두 번이라 세고, 화요일은 한 번이라 세지 않는다.
                for (date in listOf(monday.minusDays(1), monday, monday.plusDays(1))) {
                    val count = if (date == monday.plusDays(1)) 1 else 2
                    repeat(count) { createDetailVerification(promiseId, date.atTime(12, 0).atZone(detailTimeZone).toInstant()) }
                }
                clock.reset(monday.plusDays(2).atTime(12, 0).atZone(detailTimeZone).toInstant())

                getPromiseDetail(owner.id, promiseId).path("thisWeekAchievedDays").asInt() shouldBe 1
            }

            test("목표 초과 인증을 누적하되 달성률은 100을 넘기지 않고 삭제한 인증은 제외한다") {
                val owner = account("owner")
                val groupId = createDetailGroup(owner)

                // 10일부터 오늘인 12일까지 사흘 동안 매일 1회가 목표라 목표는 3회다.
                val start = detailReferenceDate.minusDays(2)
                val promiseId = createDetailPromise(groupId, owner.id, start, detailReferenceDate)

                // 10일과 11일에 한 번씩, 오늘 두 번 인증해 누적 4회로 목표 3회를 넘긴다.
                // 오늘 두 번째 인증은 하루 목표 1회를 넘어 달성률에 넣지 않으므로 3 / 3으로 100%다. 같은 날에만 4회 인증하면 1 / 3으로 33%가 된다.
                for (days in listOf(2L, 1L)) {
                    val recordedAtUtc = detailReferenceDate.minusDays(days).atTime(12, 0).atZone(detailTimeZone).toInstant()
                    createDetailVerification(promiseId, recordedAtUtc)
                }
                repeat(2) { createDetailVerification(promiseId, clock.instant()) }
                val removedId = createDetailVerification(promiseId, clock.instant())
                transaction.executeWithoutResult { entityManager.remove(entityManager.find(Verification::class.java, removedId)) }

                val detail = getPromiseDetail(owner.id, promiseId)
                detail.path("verificationCount").asLong() shouldBe 4L
                detail.path("targetVerificationCount").asLong() shouldBe 3L
                detail.path("achievementRate").asInt() shouldBe 100

                // 10일부터 오늘까지 사흘 연속 인증했다.
                detail.path("currentStreakDays").asInt() shouldBe 3
            }

            test("같은 날 여러 번 인증해도 하루 목표까지만, 한 주(월~일)에는 그 주 목표까지만 달성률에 넣고 누적 인증 횟수는 모두 센다") {
                val owner = account("owner")
                val groupId = createDetailGroup(owner)

                // 11월 30일 월요일부터 4주 동안 주 3일, 하루 2회가 목표라 전체 목표는 4주 × 3일 × 2회 = 24회다.
                val start = LocalDate.of(2026, 11, 30)
                val end = start.plusDays(27)
                val promiseId = createDetailPromise(groupId, owner.id, start, end, 3, 2)

                // 첫날 5회 인증해도 하루 목표 2회까지만 넣어 2 / 24로 8%다. 상한이 없으면 5 / 24로 21%가 된다.
                val firstDayNoon = start.atTime(12, 0).atZone(detailTimeZone).toInstant()
                repeat(5) { createDetailVerification(promiseId, firstDayNoon) }
                val firstDay = getPromiseSummary(owner.id, promiseId)
                firstDay.path("verificationCount").asLong() shouldBe 5L
                firstDay.path("targetVerificationCount").asLong() shouldBe 24L
                firstDay.path("achievementRate").asInt() shouldBe 8

                // 다음 주 월요일부터 목요일까지 나흘 동안 하루 목표인 2회씩 8회를 인증해도 그 주 목표 3일 × 2회 = 6회까지만 넣는다.
                // 2 + 6 = 8회라 8 / 24로 33%다. 상한이 없으면 13 / 24로 54%, 주간 상한이 없으면 10 / 24로 42%가 된다.
                for (days in 7L..10L) {
                    val recordedAtUtc = start.plusDays(days).atTime(12, 0).atZone(detailTimeZone).toInstant()
                    repeat(2) { createDetailVerification(promiseId, recordedAtUtc) }
                }
                val summary = getPromiseSummary(owner.id, promiseId)
                summary.path("verificationCount").asLong() shouldBe 13L
                summary.path("achievementRate").asInt() shouldBe 33

                // 11월 25일 수요일부터 4주 동안 주 3일, 하루 1회인 공약이다. 수요일부터 5일이 걸친 첫 주와 이틀만 걸친 마지막 주를 포함해 목표는 3 + 3 + 3 + 3 + 2 = 14회다.
                // 수요일부터 다음 주 화요일까지 7일 동안 하루 1회씩 인증하면 첫 주는 주간 목표 3회만, 다음 주는 2회를 넣어 5 / 14로 36%다.
                // 시작일부터 7일씩 묶으면 3 / 14로 21%, 일요일부터 한 주로 묶으면 6 / 14로 43%가 된다.
                val midweekStart = LocalDate.of(2026, 11, 25)
                val midweekEnd = midweekStart.plusDays(27)
                val midweekPromiseId = createDetailPromise(groupId, owner.id, midweekStart, midweekEnd, 3, 1)
                for (days in 0L..6L) {
                    val recordedAtUtc = midweekStart.plusDays(days).atTime(12, 0).atZone(detailTimeZone).toInstant()
                    createDetailVerification(midweekPromiseId, recordedAtUtc)
                }
                val midweekSummary = getPromiseSummary(owner.id, midweekPromiseId)
                midweekSummary.path("targetVerificationCount").asLong() shouldBe 14L
                midweekSummary.path("verificationCount").asLong() shouldBe 7L
                midweekSummary.path("achievementRate").asInt() shouldBe 36
            }
        }

        context("공약 삭제 미리보기 API") {
            test("작성자에게 제목과 함께 사라질 인증 수, 받은 응원 수만 반환하고 삭제한 인증과 다른 공약은 세지 않는다") {
                val owner = account("owner")
                val friend = account("friend")
                val groupId = group("ABC12345", owner, friend)
                val promiseId = createPromise(owner.id, createRequest(groupId)).path("promiseId").asString()
                val otherPromiseId = createPromise(owner.id, createRequest(groupId)).path("promiseId").asString()
                verification(promiseId, friend.id)
                verification(promiseId)
                val removedId = verification(promiseId)
                verification(otherPromiseId, friend.id)
                transaction.executeWithoutResult { entityManager.remove(entityManager.find(Verification::class.java, removedId)) }

                val response = call(HttpMethod.GET, deletionPreviewPath(promiseId), owner.id)

                response.status shouldBe 200
                val preview = data(response)
                preview.properties().map { it.key }.toSet() shouldBe setOf("promiseTitle", "verificationCount", "receivedCheerCount")
                preview.path("promiseTitle").asString() shouldBe "책 읽기"
                preview.path("verificationCount").asLong() shouldBe 2L
                preview.path("receivedCheerCount").asLong() shouldBe 1L
            }

            test("인증이 없는 공약은 0을 반환하고 종료된 모임에서도 작성자는 조회할 수 있다") {
                val owner = account("owner")
                val groupId = group("ABC12345", owner)
                val promiseId = createPromise(owner.id, createRequest(groupId)).path("promiseId").asString()
                transaction.executeWithoutResult { entityManager.find(Group::class.java, groupId).markAsEnded(clock.instant()) }

                val preview = data(call(HttpMethod.GET, deletionPreviewPath(promiseId), owner.id))

                preview.path("verificationCount").asLong() shouldBe 0L
                preview.path("receivedCheerCount").asLong() shouldBe 0L
            }

            test("같은 모임의 다른 참여자는 403, 모임 밖 회원과 없는 공약은 404, 로그인하지 않으면 401이다") {
                val owner = account("owner")
                val friend = account("friend")
                val outsider = account("outsider")
                val path = deletionPreviewPath(createPromise(owner.id, createRequest(group("ABC12345", owner, friend))).path("promiseId").asString())

                call(HttpMethod.GET, path, friend.id).status shouldBe 403
                code(call(HttpMethod.GET, path, outsider.id)) shouldBe "PROMISE_NOT_FOUND"
                code(call(HttpMethod.GET, deletionPreviewPath("missing"), owner.id)) shouldBe "PROMISE_NOT_FOUND"
                call(HttpMethod.GET, path, null).status shouldBe 401
                call(HttpMethod.GET, path, "missing-user").status shouldBe 401
            }

            test("삭제한 공약, 삭제한 모임, 작성자가 모임을 떠난 공약은 404다") {
                val owner = account("owner")
                val friend = account("friend")
                val deletedPromiseId = createPromise(owner.id, createRequest(group("ABC12345", owner))).path("promiseId").asString()
                val deletedGroupId = group("DEF12345", owner)
                val deletedGroupPromiseId = createPromise(owner.id, createRequest(deletedGroupId)).path("promiseId").asString()
                val leftGroupId = group("GHJ12345", owner, friend)
                val leftPromiseId = createPromise(owner.id, createRequest(leftGroupId)).path("promiseId").asString()
                call(HttpMethod.DELETE, "$basePath/$deletedPromiseId", owner.id).status shouldBe 200
                transaction.executeWithoutResult {
                    entityManager.remove(entityManager.find(Group::class.java, deletedGroupId))
                    entityManager.remove(findDetailGroupMember(leftGroupId, owner.id))
                }

                for ((promiseId, viewerId) in listOf(deletedPromiseId to owner.id, deletedGroupPromiseId to owner.id, leftPromiseId to friend.id)) {
                    code(call(HttpMethod.GET, deletionPreviewPath(promiseId), viewerId)) shouldBe "PROMISE_NOT_FOUND"
                }
            }
        }
    }

    private fun promiseDetailPath(
        promiseId: String,
        kind: String,
    ): String {
        return "/api/v1/promises/$promiseId/$kind"
    }

    private fun getPromiseSummary(
        userId: String,
        promiseId: String,
    ): JsonNode {
        return getPromiseDetailPart(userId, promiseId, "summary")
    }

    private fun getPromiseInfo(
        userId: String,
        promiseId: String,
    ): JsonNode {
        return getPromiseDetailPart(userId, promiseId, "info")
    }

    // 요약과 정보는 서로 다른 API다. 계산 규칙을 같이 확인하는 테스트는 두 응답의 값을 합쳐 읽는다.
    private fun getPromiseDetail(
        userId: String,
        promiseId: String,
    ): JsonNode {
        val merged = jsonMapper.createObjectNode()
        merged.setAll(getPromiseSummary(userId, promiseId) as ObjectNode)
        merged.setAll(getPromiseInfo(userId, promiseId) as ObjectNode)

        return merged
    }

    private fun getPromiseDetailPart(
        userId: String,
        promiseId: String,
        kind: String,
    ): JsonNode {
        val response = call(HttpMethod.GET, promiseDetailPath(promiseId, kind), userId)
        response.status shouldBe 200

        return jsonMapper.readTree(response.contentAsByteArray).path("data")
    }

    private fun createDetailGroup(
        vararg users: User,
    ): String {
        return group("PD%06d".format(++detailGroupSequence), *users)
    }

    private fun createDetailPromise(
        groupId: String,
        userId: String,
        start: LocalDate = detailReferenceDate,
        end: LocalDate = start.plusDays(27),
        weeklyDays: Int = 7,
        dailyCount: Int = 1,
    ): String {
        return transaction.execute {
            val promise = promiseFixture(findDetailGroupMember(groupId, userId).id, "책 읽기", start, end, weeklyDays, dailyCount)
            entityManager.persist(promise)
            promise.id
        }
    }

    private fun findDetailGroupMember(
        groupId: String,
        userId: String,
    ): GroupMember {
        return entityManager.createQuery("from GroupMember where groupId = :groupId and userId = :userId", GroupMember::class.java)
            .setParameter("groupId", groupId).setParameter("userId", userId).singleResult
    }

    private fun createDetailVerification(
        promiseId: String,
        recordedAtUtc: Instant,
        timeZone: ZoneId = detailTimeZone,
    ): String {
        return transaction.execute {
            val authorLocalDate = recordedAtUtc.atZone(timeZone).toLocalDate()
            val verification = verificationFixture(promiseId, recordedAtUtc, "이전 설정에서도 기록한 책 읽기 인증입니다.", authorLocalDate)
            entityManager.persist(verification)
            verification.id
        }
    }

    private fun deletionPreviewPath(
        promiseId: String,
    ): String {
        return "$basePath/$promiseId/deletion-preview"
    }

    private fun createRequest(
        groupId: String,
    ): CreatePromiseRequest {
        return CreatePromiseRequest(groupId, "  책   읽기 ", 7, 1, today, today.plusDays(27), setOf(VerificationMethod.TEXT))
    }

    private fun updateRequest(
        saved: JsonNode,
    ): UpdatePromiseRequest {
        return UpdatePromiseRequest(
            title = saved.path("promiseTitle").asString(),
            weeklyTargetDays = saved.path("weeklyTargetDays").asInt(),
            dailyTargetCount = saved.path("dailyTargetCount").asInt(),
            startsOn = LocalDate.parse(saved.path("startsOn").asString()),
            endsOn = LocalDate.parse(saved.path("endsOn").asString()),
            verificationMethods = saved.path("verificationMethods").values().map { VerificationMethod.valueOf(it.asString()) }.toSet(),
        )
    }

    private fun createPromise(
        userId: String,
        request: CreatePromiseRequest,
    ): JsonNode {
        val response = call(HttpMethod.POST, basePath, userId, request)
        response.status shouldBe 201

        return data(response)
    }

    private fun call(
        method: HttpMethod,
        path: String,
        userId: String?,
        body: Any? = null,
    ): MockHttpServletResponse {
        val builder = request(method, path)
        if (userId != null) {
            builder.with(jwt().jwt { it.subject(userId) })
        }
        if (body != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(jsonMapper.writeValueAsBytes(body))
        }

        return mockMvc.perform(builder).andReturn().response
    }

    private fun data(
        response: MockHttpServletResponse,
    ): JsonNode {
        return jsonMapper.readTree(response.contentAsByteArray).path("data")
    }

    private fun code(
        response: MockHttpServletResponse,
    ): String {
        return jsonMapper.readTree(response.contentAsByteArray).path("code").asString()
    }

    private fun account(
        name: String,
        zoneId: ZoneId? = null,
    ): User {
        return transaction.execute {
            val user = userFixture(SocialProvider.GOOGLE, name, name)
            if (zoneId != null) {
                user.updateTimeZone(zoneId)
            }
            entityManager.persist(user)
            user
        }
    }

    private fun group(
        inviteCode: String,
        vararg members: User,
    ): String {
        return transaction.execute {
            val group = groupFixture(inviteCode)
            entityManager.persist(group)
            members.forEach { entityManager.persist(groupMemberFixture(group.id, it.id)) }
            group.id
        }
    }

    private fun verification(
        promiseId: String,
        senderId: String? = null,
        recordedAtUtc: Instant = clock.instant(),
    ): String {
        return transaction.execute {
            val authorLocalDate = recordedAtUtc.atZone(ZoneId.of("Asia/Seoul")).toLocalDate()
            val verification = verificationFixture(promiseId, recordedAtUtc, "오늘의 책 읽기 실천 인증 기록입니다.", authorLocalDate)
            entityManager.persist(verification)
            if (senderId != null) {
                entityManager.persist(verificationCheerFixture(senderId, verification, CheerType.GREAT_JOB))
            }
            verification.id
        }
    }

    private fun activeCount(
        tableName: String,
        promiseId: String,
    ): Long {
        return database.queryForObject("select count(*) from $tableName where promise_id = ? and deleted_at is null", Long::class.java, promiseId)!!
    }

    private fun awaitBlockedRequest() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        val waiting = entityManager.createNativeQuery("select exists (select 1 from pg_locks where not granted and pg_backend_pid() = any(pg_blocking_pids(pid)))")
        while (System.nanoTime() < deadline) {
            if (waiting.singleResult == true) {
                return
            }
            Thread.sleep(20)
        }
        error("공약 요청이 다른 트랜잭션의 행 잠금을 기다리지 않았습니다.")
    }
}
