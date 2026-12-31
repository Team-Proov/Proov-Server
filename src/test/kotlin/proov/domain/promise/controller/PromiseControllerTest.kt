package proov.domain.promise.controller

import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.transaction.support.TransactionTemplate
import proov.common.IntegrationSpec
import proov.common.countStatements
import proov.config.AdjustableClock
import proov.config.AdjustableClockConfig
import proov.domain.cheer.enums.CheerType
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.promise.dto.request.CreatePromiseRequest
import proov.domain.promise.dto.request.UpdatePromiseRequest
import proov.domain.promise.entity.Promise
import proov.domain.promise.enums.VerificationMethod
import proov.domain.s3.entity.Image
import proov.domain.s3.enums.ImageStatus
import proov.domain.s3.enums.ImageTargetType
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.verification.entity.Verification
import proov.fixtures.DatabaseFixture
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.sql.Timestamp
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import proov.fixtures.groupFixture
import proov.fixtures.groupMemberFixture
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
    @Autowired private val database: JdbcTemplate,
    @Autowired private val clock: AdjustableClock,
) : IntegrationSpec() {
    private val today get() = clock.instant().atZone(ZoneId.of("Asia/Seoul")).toLocalDate()
    private val fixture = DatabaseFixture(transaction, entityManager, clock)
    private val basePath = "/api/v1/promises"
    private val detailTimeZone = ZoneId.of("Asia/Seoul")
    private val detailReferenceDate = LocalDate.of(2026, 12, 12)

    init {
        beforeEach {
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

        test("날짜는 YYYY-MM-DD만 받고 UTC 시각이나 다른 형식으로 보내면 저장하지 않는다") {
            val owner = account("owner")
            val groupId = group("ABC12345", owner)
            val body = mapOf(
                "groupId" to groupId,
                "title" to "책 읽기",
                "weeklyTargetDays" to 7,
                "dailyTargetCount" to 1,
                "startsOn" to "2026-12-13",
                "endsOn" to "2026-12-26",
                "verificationMethods" to listOf("TEXT"),
            )

            // 첫 값은 서울의 13일 0시를 UTC로 바꾼 것이다. 날짜만 잘라 쓰면 시작일이 하루 앞당겨진다.
            val invalidDates = listOf(
                "2026-12-12T15:00:00Z",
                "2026-12-12T15:00:00.000Z",
                "2026-12-13T00:00:00+09:00",
                "2026-12-13T00:00:00",
                "20261213",
                20800,
            )
            for (invalidDate in invalidDates) {
                for (field in listOf("startsOn", "endsOn")) {
                    val response = call(HttpMethod.POST, basePath, owner.id, body + (field to invalidDate))
                    response.status shouldBe 400
                    code(response) shouldBe "INVALID_INPUT"
                }
            }
            database.queryForObject("select count(*) from promises", Long::class.java) shouldBe 0L

            val saved = data(call(HttpMethod.POST, basePath, owner.id, body))
            saved.path("startsOn").asString() shouldBe "2026-12-13"
            saved.path("endsOn").asString() shouldBe "2026-12-26"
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

        test("공약을 삭제하면 그 공약의 인증 사진만 정리 대상으로 바꾼다") {
            val owner = account("owner")
            val groupId = group("ABC12345", owner)
            val id = createPromise(owner.id, createRequest(groupId)).path("promiseId").asString()
            val otherId = createPromise(owner.id, createRequest(groupId)).path("promiseId").asString()
            val deletedImageIds = listOf(fixture.saveAttachedImage(owner.id, ImageTargetType.VERIFICATION, verification(id)), fixture.saveAttachedImage(owner.id, ImageTargetType.VERIFICATION, verification(id)))
            val keptImageId = fixture.saveAttachedImage(owner.id, ImageTargetType.VERIFICATION, verification(otherId))

            call(HttpMethod.DELETE, "$basePath/$id", owner.id).status shouldBe 200

            transaction.executeWithoutResult {
                for (imageId in deletedImageIds) {
                    val image = entityManager.find(Image::class.java, imageId)
                    image.status shouldBe ImageStatus.DISCARDED
                    image.targetType shouldBe null
                    image.targetId shouldBe null
                }
                entityManager.find(Image::class.java, keptImageId).status shouldBe ImageStatus.UPLOADED
            }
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

        context("GET /api/v1/promises/{promiseId}/summary") {
            test("작성자는 진행 중인 공약의 인증 횟수와 달성 현황, 남은 수정 횟수를 조회한다") {
                val authorId = fixture.saveUser()
                val groupId = fixture.saveGroup()
                val promiseId = fixture.savePromise(fixture.joinGroup(groupId, authorId), LocalDate.of(2026, 12, 11), LocalDate.of(2026, 12, 20))
                fixture.saveDailyVerifications(promiseId, LocalDate.of(2026, 12, 11), dayCount = 2)

                val response = call(HttpMethod.GET, "$basePath/$promiseId/summary", authorId)
                response.status shouldBe 200

                val summary = data(response)
                summary.properties().map { it.key }.toSet() shouldBe setOf(
                    "promiseTitle", "groupId", "groupName", "isMine", "endsOn", "isEnded", "progress", "remainingRevisionCount",
                )
                summary.path("promiseTitle").asString() shouldBe "책 읽기"
                summary.path("groupId").asString() shouldBe groupId
                summary.path("groupName").asString() shouldBe "책 읽는 모임"
                summary.path("isMine").asBoolean() shouldBe true
                summary.path("endsOn").asString() shouldBe "2026-12-20"
                summary.path("isEnded").asBoolean() shouldBe false
                summary.path("progress").path("verificationCount").asLong() shouldBe 2L
                summary.path("remainingRevisionCount").asInt() shouldBe 3

                // 매일 1회씩 10일이 목표라 2 / 10으로 20%다.
                summary.path("progress").path("achievementRate").asInt() shouldBe 20
                summary.path("progress").path("currentStreakDays").asInt() shouldBe 2
                summary.path("progress").path("targetVerificationCount").asLong() shouldBe 10L
            }

            test("같은 모임의 친구도 조회하지만 남은 수정 횟수는 볼 수 없다") {
                val authorId = fixture.saveUser()
                val friendId = fixture.saveUser()
                val groupId = fixture.saveGroup()
                fixture.joinGroup(groupId, friendId)
                val promiseId = fixture.savePromise(fixture.joinGroup(groupId, authorId), today, today.plusDays(6))

                val response = call(HttpMethod.GET, "$basePath/$promiseId/summary", friendId)
                response.status shouldBe 200
                data(response).path("isMine").asBoolean() shouldBe false
                data(response).path("remainingRevisionCount").isNull shouldBe true
            }

            test("작성자 날짜로 종료일이 지나면 종료된 공약이 되고 달성 현황은 null이다") {
                val authorId = fixture.saveUser(ZoneId.of("America/Los_Angeles"))
                val friendInSeoulId = fixture.saveUser()
                val groupId = fixture.saveGroup()
                fixture.joinGroup(groupId, friendInSeoulId)
                val promiseId = fixture.savePromise(fixture.joinGroup(groupId, authorId), LocalDate.of(2026, 12, 11), LocalDate.of(2026, 12, 17))
                fixture.saveVerification(promiseId)

                // 서울은 18일이지만 작성자가 있는 로스앤젤레스는 아직 종료일인 17일 밤이다.
                clock.reset(Instant.parse("2026-12-18T07:59:59Z"))
                for (viewerId in listOf(authorId, friendInSeoulId)) {
                    val response = call(HttpMethod.GET, "$basePath/$promiseId/summary", viewerId)
                    response.status shouldBe 200
                    data(response).path("isEnded").asBoolean() shouldBe false
                    data(response).path("progress").isNull shouldBe false
                }

                clock.reset(Instant.parse("2026-12-18T08:00:00Z"))
                for (viewerId in listOf(authorId, friendInSeoulId)) {
                    val response = call(HttpMethod.GET, "$basePath/$promiseId/summary", viewerId)
                    response.status shouldBe 200
                    data(response).path("isEnded").asBoolean() shouldBe true
                    data(response).path("progress").isNull shouldBe true
                }
            }

            test("공약 기간이 남았어도 모임이 종료되면 달성률은 null이다") {
                val authorId = fixture.saveUser()
                val groupId = fixture.saveGroup()
                val promiseId = fixture.savePromise(fixture.joinGroup(groupId, authorId), today, today.plusDays(6))
                fixture.saveVerification(promiseId)
                fixture.endGroup(groupId)

                val response = call(HttpMethod.GET, "$basePath/$promiseId/summary", authorId)
                response.status shouldBe 200
                data(response).path("progress").path("achievementRate").isNull shouldBe true
                data(response).path("progress").path("currentStreakDays").asInt() shouldBe 1
            }

            test("하루 목표와 주간 목표를 넘긴 인증은 인증 횟수에만 세고 달성률에는 넣지 않는다") {
                val authorId = fixture.saveUser()

                // 12월 7일 월요일부터 2주 동안 주 3일, 하루 2회가 목표라 전체 목표는 2주 × 3일 × 2회 = 12회다.
                val monday = LocalDate.of(2026, 12, 7)
                val promiseId = fixture.savePromise(fixture.joinGroup(fixture.saveGroup(), authorId), monday, monday.plusDays(13), 3, 2)

                // 월요일에 5회, 화요일부터 목요일까지 2회씩 모두 11회 인증했다.
                // 월요일은 2회까지만, 한 주에는 3일까지만 세어 6 / 12로 50%다.
                repeat(5) { fixture.saveVerificationOn(promiseId, monday) }
                for (days in 1L..3L) {
                    repeat(2) { fixture.saveVerificationOn(promiseId, monday.plusDays(days)) }
                }

                val response = call(HttpMethod.GET, "$basePath/$promiseId/summary", authorId)
                response.status shouldBe 200
                data(response).path("progress").path("verificationCount").asLong() shouldBe 11L
                data(response).path("progress").path("targetVerificationCount").asLong() shouldBe 12L
                data(response).path("progress").path("achievementRate").asInt() shouldBe 50
            }

            test("공약을 수정하면 이전 인증은 그대로 세고 목표와 달성률은 새 설정으로 계산한다") {
                val authorId = fixture.saveUser()
                val startsOn = LocalDate.of(2026, 12, 7)
                val promiseId = fixture.savePromise(fixture.joinGroup(fixture.saveGroup(), authorId), startsOn, startsOn.plusDays(6), 4, 2)
                fixture.saveDailyVerifications(promiseId, startsOn, dayCount = 2)

                transaction.executeWithoutResult {
                    val promise = entityManager.find(Promise::class.java, promiseId)
                    promise.revise(promise.title, 4, 1, startsOn, startsOn.plusDays(6), today)
                }

                // 목표가 4일 × 2회 = 8회에서 4일 × 1회 = 4회로 줄어 2 / 4로 50%다.
                val response = call(HttpMethod.GET, "$basePath/$promiseId/summary", authorId)
                response.status shouldBe 200
                data(response).path("progress").path("verificationCount").asLong() shouldBe 2L
                data(response).path("progress").path("targetVerificationCount").asLong() shouldBe 4L
                data(response).path("progress").path("achievementRate").asInt() shouldBe 50
                data(response).path("remainingRevisionCount").asInt() shouldBe 2
            }

            test("친구가 조회해도 연속 인증 일수는 작성자의 오늘로 계산한다") {
                val authorId = fixture.saveUser(ZoneId.of("America/Los_Angeles"))
                val friendInSeoulId = fixture.saveUser()
                val groupId = fixture.saveGroup()
                fixture.joinGroup(groupId, friendInSeoulId)
                val promiseId = fixture.savePromise(fixture.joinGroup(groupId, authorId), LocalDate.of(2026, 12, 9), LocalDate.of(2026, 12, 20))

                // 작성자 날짜로 9일과 10일에 인증했다. 작성자의 오늘은 11일이라 이어지지만, 서울의 오늘인 12일로 세면 끊긴다.
                fixture.saveVerification(promiseId, Instant.parse("2026-12-10T07:59:59Z"))
                fixture.saveVerification(promiseId, Instant.parse("2026-12-10T08:00:00Z"))

                val response = call(HttpMethod.GET, "$basePath/$promiseId/summary", friendInSeoulId)
                response.status shouldBe 200
                data(response).path("progress").path("currentStreakDays").asInt() shouldBe 2
            }

            test("시간대를 정하지 않은 작성자의 오늘은 서울 날짜로 정한다") {
                val authorId = fixture.saveUser()
                val promiseId = fixture.savePromise(fixture.joinGroup(fixture.saveGroup(), authorId), LocalDate.of(2026, 12, 10), LocalDate.of(2026, 12, 20))
                fixture.saveVerificationOn(promiseId, LocalDate.of(2026, 12, 10))

                // 서울은 12일 0시 30분이라 10일에 한 인증은 끊겼다. 아직 11일인 UTC로 정하면 1일로 남는다.
                clock.reset(Instant.parse("2026-12-11T15:30:00Z"))
                val response = call(HttpMethod.GET, "$basePath/$promiseId/summary", authorId)
                response.status shouldBe 200
                data(response).path("progress").path("currentStreakDays").asInt() shouldBe 0
            }

            test("모임 밖 회원과 모임을 나간 회원, 없거나 삭제된 공약은 같은 404를 받는다") {
                val authorId = fixture.saveUser()
                val outsiderId = fixture.saveUser()
                val leftMemberId = fixture.saveUser()
                val groupId = fixture.saveGroup()
                fixture.softDelete(GroupMember::class.java, fixture.joinGroup(groupId, leftMemberId))
                val groupMemberId = fixture.joinGroup(groupId, authorId)
                val promiseId = fixture.savePromise(groupMemberId, today, today.plusDays(6))
                val deletedPromiseId = fixture.savePromise(groupMemberId, today, today.plusDays(6))
                fixture.softDelete(Promise::class.java, deletedPromiseId)

                for ((userId, id) in listOf(outsiderId to promiseId, leftMemberId to promiseId, authorId to deletedPromiseId, authorId to "missing-promise")) {
                    val response = call(HttpMethod.GET, "$basePath/$id/summary", userId)
                    response.status shouldBe 404
                    code(response) shouldBe "PROMISE_NOT_FOUND"
                }
            }

            test("로그인하지 않았거나 JWT의 회원이 없으면 401을 받는다") {
                call(HttpMethod.GET, "$basePath/missing/summary", null).status shouldBe 401
                call(HttpMethod.GET, "$basePath/missing/summary", "missing-user").status shouldBe 401
            }

            test("진행 중이면 SQL 세 번으로 읽고 종료됐거나 볼 수 없는 공약이면 인증을 조회하지 않는다") {
                val authorId = fixture.saveUser()
                val outsiderId = fixture.saveUser()
                val promiseId = fixture.savePromise(fixture.joinGroup(fixture.saveGroup(), authorId), LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 20))
                fixture.saveDailyVerifications(promiseId, LocalDate.of(2026, 12, 1), dayCount = 12)

                entityManager.countStatements {
                    call(HttpMethod.GET, "$basePath/$promiseId/summary", authorId).status shouldBe 200
                } shouldBe 3L
                entityManager.countStatements {
                    call(HttpMethod.GET, "$basePath/$promiseId/summary", outsiderId).status shouldBe 404
                } shouldBe 2L

                clock.reset(Instant.parse("2026-12-21T03:00:00Z"))
                entityManager.countStatements {
                    call(HttpMethod.GET, "$basePath/$promiseId/summary", authorId).status shouldBe 200
                } shouldBe 2L
            }
        }

        context("GET /api/v1/promises/{promiseId}") {
            test("작성자는 설정한 인증 방식과 공약 기간, 인증 주기와 이번 주 달성 일수를 조회한다") {
                val owner = account("owner")
                val groupId = group("ABC12345", owner)
                val groupMemberId = findDetailGroupMember(groupId, owner.id).id
                val promiseId = fixture.savePromise(groupMemberId, detailReferenceDate, detailReferenceDate.plusDays(27), 7, 1)

                val response = call(HttpMethod.GET, "$basePath/$promiseId", owner.id)
                response.status shouldBe 200

                val detail = data(response)
                detail.properties().map { it.key }.toSet() shouldBe setOf(
                    "verificationMethods", "startsOn", "endsOn", "weeklyTargetDays", "dailyTargetCount", "thisWeekAchievedDays", "todayVerificationCount",
                )
                detail.path("verificationMethods").values().map { it.asString() } shouldBe listOf("TEXT")
                detail.path("startsOn").asString() shouldBe "2026-12-12"
                detail.path("endsOn").asString() shouldBe "2027-01-08"
                detail.path("weeklyTargetDays").asInt() shouldBe 7
                detail.path("dailyTargetCount").asInt() shouldBe 1
                detail.path("thisWeekAchievedDays").asInt() shouldBe 0
                detail.path("todayVerificationCount").asLong() shouldBe 0L
            }

            test("모임의 다른 참여자는 403이고 모임이 종료된 뒤에도 작성자는 볼 수 있다") {
                val owner = account("owner")
                val friend = account("friend")
                val groupId = group("ABC12345", owner, friend)
                val groupMemberId = findDetailGroupMember(groupId, owner.id).id
                val promiseId = fixture.savePromise(groupMemberId, detailReferenceDate, detailReferenceDate.plusDays(27), 7, 1)

                val forbidden = call(HttpMethod.GET, "$basePath/$promiseId", friend.id)
                forbidden.status shouldBe 403
                code(forbidden) shouldBe "FORBIDDEN"

                transaction.executeWithoutResult { entityManager.find(Group::class.java, groupId).markAsEnded(clock.instant()) }
                val response = call(HttpMethod.GET, "$basePath/$promiseId", owner.id)
                response.status shouldBe 200
                data(response).path("weeklyTargetDays").asInt() shouldBe 7
            }

            test("모임 밖 회원과 없거나 삭제된 공약은 같은 404를 받는다") {
                val owner = account("owner")
                val outsider = account("outsider")
                val groupId = group("ABC12345", owner)
                val groupMemberId = findDetailGroupMember(groupId, owner.id).id
                val promiseId = fixture.savePromise(groupMemberId, detailReferenceDate, detailReferenceDate.plusDays(27), 7, 1)

                for ((userId, id) in listOf(outsider.id to promiseId, owner.id to "missing-promise")) {
                    val response = call(HttpMethod.GET, "$basePath/$id", userId)
                    response.status shouldBe 404
                    code(response) shouldBe "PROMISE_NOT_FOUND"
                }

                transaction.executeWithoutResult { entityManager.remove(entityManager.find(Promise::class.java, promiseId)) }
                call(HttpMethod.GET, "$basePath/$promiseId", owner.id).status shouldBe 404
            }

            test("인증하지 않았거나 JWT의 회원이 없으면 401을 받는다") {
                call(HttpMethod.GET, "$basePath/missing", null).status shouldBe 401
                call(HttpMethod.GET, "$basePath/missing", "missing-user").status shouldBe 401
            }

            test("인증이 많아도 SQL 네 번으로 읽고 외부 회원이면 집계 전에 거절한다") {
                val owner = account("owner")
                val outsider = account("outsider")
                val groupId = group("ABC12345", owner)
                val groupMemberId = findDetailGroupMember(groupId, owner.id).id
                val promiseId = fixture.savePromise(groupMemberId, detailReferenceDate, detailReferenceDate.plusDays(27), 7, 1)
                repeat(30) { fixture.saveVerification(promiseId, clock.instant().minusSeconds(it.toLong())) }

                entityManager.countStatements {
                    val response = call(HttpMethod.GET, "$basePath/$promiseId", owner.id)
                    response.status shouldBe 200
                    data(response).path("thisWeekAchievedDays").asInt() shouldBe 1
                } shouldBe 4L
                entityManager.countStatements {
                    call(HttpMethod.GET, "$basePath/$promiseId", outsider.id).status shouldBe 404
                } shouldBe 2L
            }

            test("현지 날짜가 전날로 돌아가도 같은 주에 달성한 날은 유지하고 오늘 인증 수는 새 날짜로 센다") {
                val owner = account("owner", detailTimeZone)
                val groupId = group("ABC12345", owner)
                val groupMemberId = findDetailGroupMember(groupId, owner.id).id
                val promiseId = fixture.savePromise(groupMemberId, detailReferenceDate, detailReferenceDate.plusDays(27), 7, 1)
                for (days in listOf(0L, 1L)) {
                    fixture.saveVerification(promiseId, detailReferenceDate.minusDays(days).atStartOfDay(detailTimeZone).toInstant())
                }
                fixture.saveVerification(promiseId, clock.instant())
                val responseInSeoul = call(HttpMethod.GET, "$basePath/$promiseId", owner.id)
                responseInSeoul.status shouldBe 200
                data(responseInSeoul).path("todayVerificationCount").asLong() shouldBe 2L

                // 서울은 12일 정오이고, 옮겨 간 로스앤젤레스는 아직 11일 저녁이다.
                transaction.executeWithoutResult { entityManager.find(User::class.java, owner.id).updateTimeZone(ZoneId.of("America/Los_Angeles")) }

                val response = call(HttpMethod.GET, "$basePath/$promiseId", owner.id)
                response.status shouldBe 200

                val detail = data(response)
                detail.path("thisWeekAchievedDays").asInt() shouldBe 2
                detail.path("todayVerificationCount").asLong() shouldBe 1L
            }

            test("이번 주 달성 일수는 월요일부터 하루 목표를 채운 날만 센다") {
                val owner = account("owner")
                val monday = detailReferenceDate.with(DayOfWeek.MONDAY)
                val groupId = group("ABC12345", owner)
                val groupMemberId = findDetailGroupMember(groupId, owner.id).id
                val promiseId = fixture.savePromise(groupMemberId, monday.minusDays(7), monday.plusDays(20), 3, 2)

                // 지난주 일요일은 두 번 채웠어도 빼고, 이번 주 월요일은 두 번이라 세고, 화요일은 한 번이라 세지 않는다.
                for (date in listOf(monday.minusDays(1), monday, monday.plusDays(1))) {
                    val count = if (date == monday.plusDays(1)) 1 else 2
                    repeat(count) { fixture.saveVerification(promiseId, date.atTime(12, 0).atZone(detailTimeZone).toInstant()) }
                }
                clock.reset(monday.plusDays(2).atTime(12, 0).atZone(detailTimeZone).toInstant())

                val response = call(HttpMethod.GET, "$basePath/$promiseId", owner.id)
                response.status shouldBe 200
                data(response).path("thisWeekAchievedDays").asInt() shouldBe 1
            }

            test("이번 주에 주간 목표보다 많은 날을 채워도 달성 일수는 주간 목표까지만 센다") {
                val owner = account("owner")
                val monday = detailReferenceDate.with(DayOfWeek.MONDAY)
                val groupId = group("ABC12345", owner)
                val groupMemberId = findDetailGroupMember(groupId, owner.id).id
                val promiseId = fixture.savePromise(groupMemberId, monday, monday.plusDays(6), 3, 1)

                // 주 3일이 목표인 공약에 월요일부터 목요일까지 나흘 인증한다.
                for (days in 0L..3L) {
                    fixture.saveVerification(promiseId, monday.plusDays(days).atTime(12, 0).atZone(detailTimeZone).toInstant())
                }
                clock.reset(monday.plusDays(3).atTime(13, 0).atZone(detailTimeZone).toInstant())

                val response = call(HttpMethod.GET, "$basePath/$promiseId", owner.id)
                response.status shouldBe 200
                data(response).path("thisWeekAchievedDays").asInt() shouldBe 3
            }

            test("주 3일 하루 2회인 공약에 6일 동안 한 번씩 인증해도 하루 목표를 채운 날은 없다") {
                val owner = account("owner", detailTimeZone)
                val monday = LocalDate.of(2026, 12, 7)
                val groupId = group("ABC12345", owner)
                val groupMemberId = findDetailGroupMember(groupId, owner.id).id
                val promiseId = fixture.savePromise(groupMemberId, monday, monday.plusDays(6), 3, 2)
                repeat(6) { day ->
                    val recordedAt = monday.plusDays(day.toLong()).atTime(10, 0).atZone(detailTimeZone).toInstant()
                    fixture.saveVerification(promiseId, recordedAt)
                }

                val response = call(HttpMethod.GET, "$basePath/$promiseId", owner.id)
                response.status shouldBe 200
                data(response).path("thisWeekAchievedDays").asInt() shouldBe 0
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

    private fun findDetailGroupMember(
        groupId: String,
        userId: String,
    ): GroupMember {
        return entityManager.createQuery("from GroupMember where groupId = :groupId and userId = :userId", GroupMember::class.java)
            .setParameter("groupId", groupId).setParameter("userId", userId).singleResult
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
