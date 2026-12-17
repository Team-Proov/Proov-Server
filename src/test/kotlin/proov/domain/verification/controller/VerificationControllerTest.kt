package proov.domain.verification.controller

import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import jakarta.persistence.LockModeType
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.transaction.support.TransactionTemplate
import proov.common.IntegrationSpec
import proov.config.AdjustableClock
import proov.config.AdjustableClockConfig
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.promise.entity.Promise
import proov.domain.promise.enums.VerificationMethod
import proov.domain.s3.entity.StoredPhoto
import proov.domain.s3.enums.PhotoContentType
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.verification.dto.request.CreateVerificationRequest
import proov.domain.verification.entity.Verification
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.JsonNode
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@ApplyExtension(SpringExtension::class)
@Import(AdjustableClockConfig::class)
class VerificationControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val transaction: TransactionTemplate,
    @Autowired private val entityManager: EntityManager,
    @Autowired private val database: JdbcTemplate,
    @Autowired private val clock: AdjustableClock,
) : IntegrationSpec() {
    private val today = LocalDate.of(2026, 12, 12)
    private val content = "오늘도 약속한 만큼 책을 읽고 기록을 남겼어요."

    init {
        beforeEach {
            clock.reset(Instant.parse("2026-12-12T03:00:00Z"))
        }

        context("인증 등록 API") {
            test("인증 ID와 공약, 요청 시각, 작성자 시간대 날짜를 반환하고 앞뒤 공백을 뺀 내용을 저장한다") {
                clock.reset(Instant.parse("2026-12-12T03:00:00.123456789Z"))
                val owner = user("owner")
                val groupId = group(owner)
                val promiseId = promise(groupId, owner.id, today)

                val response = register(owner.id, promiseId, "  $content\n")
                response.status shouldBe 201
                val created = data(response)
                created.properties().map { it.key }.toSet() shouldBe setOf(
                    "verificationId", "promiseId", "groupId", "recordedAt", "verificationDate",
                    "todayVerificationCount", "dailyTargetCount", "previousAchievementRate", "achievementRate",
                )
                created.path("promiseId").asString() shouldBe promiseId
                created.path("groupId").asString() shouldBe groupId
                created.path("recordedAt").asString() shouldBe "2026-12-12T03:00:00.123456Z"
                created.path("verificationDate").asString() shouldBe "2026-12-12"

                transaction.executeWithoutResult {
                    val verification = entityManager.find(Verification::class.java, created.path("verificationId").asString())
                    verification.promiseId shouldBe promiseId
                    verification.content shouldBe content
                    verification.recordedAt shouldBe Instant.parse("2026-12-12T03:00:00.123456Z")
                    verification.verificationDate shouldBe today
                }
            }

            test("첫 인증에서만 온보딩을 완료하고 이후 인증은 회원 정보를 다시 쓰지 않는다") {
                val owner = user("owner")
                val promiseId = promise(group(owner), owner.id, today)
                onboardingCompleted(owner.id) shouldBe false

                register(owner.id, promiseId).status shouldBe 201
                onboardingCompleted(owner.id) shouldBe true
                val updatedAt = database.queryForObject("select updated_at from users where id = ?", Instant::class.java, owner.id)

                register(owner.id, promiseId).status shouldBe 201
                onboardingCompleted(owner.id) shouldBe true
                database.queryForObject("select updated_at from users where id = ?", Instant::class.java, owner.id) shouldBe updatedAt
            }

            test("하루 목표 횟수를 넘겨도 같은 날 같은 공약에 여러 번 인증할 수 있다") {
                val owner = user("owner")
                val promiseId = promise(group(owner), owner.id, today)

                repeat(3) { register(owner.id, promiseId).status shouldBe 201 }
                storedVerificationCount() shouldBe 3L
            }

            test("완료 화면에 표시할 오늘 인증 수와 하루 목표, 등록 전후 달성률을 반환하고 달성률은 100에서 멈춘다") {
                val owner = user("owner")
                val promiseId = promise(group(owner), owner.id, today.minusDays(1), today.plusDays(1))
                verification(promiseId, clock.instant().minus(Duration.ofDays(1)))

                val first = data(register(owner.id, promiseId))
                first.path("todayVerificationCount").asLong() shouldBe 1L
                first.path("dailyTargetCount").asInt() shouldBe 1
                first.path("previousAchievementRate").asInt() shouldBe 33
                first.path("achievementRate").asInt() shouldBe 67

                val second = data(register(owner.id, promiseId))
                second.path("todayVerificationCount").asLong() shouldBe 2L
                second.path("previousAchievementRate").asInt() shouldBe 67
                second.path("achievementRate").asInt() shouldBe 100

                val third = data(register(owner.id, promiseId))
                third.path("todayVerificationCount").asLong() shouldBe 3L
                third.path("previousAchievementRate").asInt() shouldBe 100
                third.path("achievementRate").asInt() shouldBe 100
            }

            test("오늘 인증 수는 인증할 때 저장한 날짜로 세어 회원이 시간대를 옮겨도 지난 인증이 섞이지 않고 삭제한 인증은 뺀다") {
                clock.reset(Instant.parse("2026-12-12T22:59:59Z"))
                val owner = user("owner", ZoneId.of("Europe/Rome"))
                val promiseId = promise(group(owner), owner.id, today.minusDays(2), today.plusDays(2))

                // 로마의 12일 23:59:59에 두 건을 남기고 한 건을 지운다. 1초 뒤 로마는 13일이 되어 오늘 횟수가 다시 1부터 시작한다.
                data(register(owner.id, promiseId)).path("todayVerificationCount").asLong() shouldBe 1L
                val deletedVerificationId = data(register(owner.id, promiseId)).path("verificationId").asString()
                transaction.executeWithoutResult { entityManager.remove(entityManager.find(Verification::class.java, deletedVerificationId)) }
                clock.advance(Duration.ofSeconds(1))
                val nextDay = data(register(owner.id, promiseId))
                nextDay.path("verificationDate").asString() shouldBe "2026-12-13"
                nextDay.path("todayVerificationCount").asLong() shouldBe 1L
                nextDay.path("previousAchievementRate").asInt() shouldBe 20
                nextDay.path("achievementRate").asInt() shouldBe 40

                // 로스앤젤레스로 옮기면 같은 시각이 12일 오후다. 시각 범위로 세면 앞의 인증이 모두 이날에 들어오지만 저장한 날짜가 12일인 한 건만 더한다.
                transaction.executeWithoutResult { entityManager.find(User::class.java, owner.id).updateTimeZone(ZoneId.of("America/Los_Angeles")) }
                val moved = data(register(owner.id, promiseId))
                moved.path("verificationDate").asString() shouldBe "2026-12-12"
                moved.path("todayVerificationCount").asLong() shouldBe 2L
                moved.path("previousAchievementRate").asInt() shouldBe 40
                moved.path("achievementRate").asInt() shouldBe 60
            }

            test("같은 공약에 동시에 등록해도 오늘 인증 수와 달성률이 서로 이어진다") {
                val owner = user("owner")
                val promiseId = promise(group(owner), owner.id, today, today.plusDays(2))
                val executor = Executors.newFixedThreadPool(2)
                try {
                    val responses = executor.invokeAll((1..2).map { Callable { register(owner.id, promiseId) } }).map { it.get(15, TimeUnit.SECONDS) }
                    responses.map { it.status } shouldBe listOf(201, 201)
                    val results = responses.map { data(it) }
                    results.map { it.path("todayVerificationCount").asLong() }.sorted() shouldBe listOf(1L, 2L)
                    results.map { it.path("previousAchievementRate").asInt() }.sorted() shouldBe listOf(0, 33)
                    results.map { it.path("achievementRate").asInt() }.sorted() shouldBe listOf(33, 67)
                    storedVerificationCount() shouldBe 2L
                } finally {
                    executor.shutdownNow()
                }
            }

            test("공약 시작 전과 종료 후에는 인증할 수 없고 시작일과 종료일 당일에는 인증할 수 있다") {
                val owner = user("owner")
                val groupId = group(owner)
                val upcomingPromiseId = promise(groupId, owner.id, today.plusDays(1))
                val finishedPromiseId = promise(groupId, owner.id, today.minusDays(3), today.minusDays(1))
                for (promiseId in listOf(upcomingPromiseId, finishedPromiseId)) {
                    val response = register(owner.id, promiseId)
                    response.status shouldBe 409
                    code(response) shouldBe "VERIFICATION_OUTSIDE_PROMISE_PERIOD"
                }
                storedVerificationCount() shouldBe 0L
                onboardingCompleted(owner.id) shouldBe false

                register(owner.id, promise(groupId, owner.id, today)).status shouldBe 201
                register(owner.id, promise(groupId, owner.id, today.minusDays(2), today)).status shouldBe 201
            }

            test("공약 기간은 회원 시간대의 자정을 경계로 판정하고 시간대가 없으면 서울 날짜를 쓴다") {
                clock.reset(Instant.parse("2026-12-12T14:59:59Z"))
                val seoulMember = user("seoul")
                val westernMember = user("western", ZoneId.of("America/Los_Angeles"))
                val groupId = group(seoulMember, westernMember)
                val seoulPromiseId = promise(groupId, seoulMember.id, today.minusDays(2), today)
                val westernPromiseId = promise(groupId, westernMember.id, today.minusDays(2), today)

                data(register(seoulMember.id, seoulPromiseId)).path("verificationDate").asString() shouldBe "2026-12-12"
                clock.advance(Duration.ofSeconds(1))
                code(register(seoulMember.id, seoulPromiseId)) shouldBe "VERIFICATION_OUTSIDE_PROMISE_PERIOD"

                // 서울이 13일이 된 같은 시각에도 로스앤젤레스는 12일 아침이라 종료일 당일로 인증된다.
                data(register(westernMember.id, westernPromiseId)).path("verificationDate").asString() shouldBe "2026-12-12"
                clock.reset(Instant.parse("2026-12-13T07:59:59Z"))
                register(westernMember.id, westernPromiseId).status shouldBe 201
                clock.advance(Duration.ofSeconds(1))
                code(register(westernMember.id, westernPromiseId)) shouldBe "VERIFICATION_OUTSIDE_PROMISE_PERIOD"
            }

            test("인증한 날짜는 등록할 때의 회원 시간대로 정해 저장하고 회원이 시간대를 옮겨도 저장한 날짜는 그대로다") {
                clock.reset(Instant.parse("2026-12-12T22:59:59Z"))
                val owner = user("owner", ZoneId.of("Europe/Rome"))
                val promiseId = promise(group(owner), owner.id, today)

                // 로마의 12일 23:59:59와 13일 0시다. 서울 날짜로는 두 시각 모두 13일이다.
                data(register(owner.id, promiseId)).path("verificationDate").asString() shouldBe "2026-12-12"
                clock.advance(Duration.ofSeconds(1))
                data(register(owner.id, promiseId)).path("verificationDate").asString() shouldBe "2026-12-13"

                // 시간대를 옮긴 뒤의 인증만 새 시간대의 날짜로 저장한다. 로스앤젤레스는 같은 시각이 12일 오후다.
                transaction.executeWithoutResult { entityManager.find(User::class.java, owner.id).updateTimeZone(ZoneId.of("America/Los_Angeles")) }
                data(register(owner.id, promiseId)).path("verificationDate").asString() shouldBe "2026-12-12"
                database.queryForList("select verified_on from verifications order by verified_at, id", LocalDate::class.java) shouldBe listOf(
                    LocalDate.of(2026, 12, 12),
                    LocalDate.of(2026, 12, 13),
                    LocalDate.of(2026, 12, 12),
                )
            }

            test("글 인증을 허용하지 않은 공약은 인증 방식 불일치로 거절한다") {
                val owner = user("owner")
                val groupId = group(owner)
                val promiseId = promise(groupId, owner.id, today, verificationMethods = setOf(VerificationMethod.PHOTO))

                val response = register(owner.id, promiseId)

                response.status shouldBe 400
                code(response) shouldBe "VERIFICATION_METHOD_MISMATCH"
                storedVerificationCount() shouldBe 0L
                onboardingCompleted(owner.id) shouldBe false
            }

            test("사진만 선택한 공약은 사진만 보내 인증하고 내용 없이 저장하며 사진을 그 인증에 연결한다") {
                val owner = user("owner")
                val promiseId = promise(group(owner), owner.id, today, verificationMethods = setOf(VerificationMethod.PHOTO))
                val photoId = photo(owner.id)

                val response = register(owner.id, promiseId, null, photoId)
                response.status shouldBe 201
                val verificationId = data(response).path("verificationId").asString()
                data(response).path("verificationDate").asString() shouldBe "2026-12-12"
                database.queryForObject("select content from verifications where id = ?", String::class.java, verificationId) shouldBe null
                database.queryForObject("select verified_on from verifications where id = ?", LocalDate::class.java, verificationId) shouldBe today
                database.queryForObject("select target_type from stored_photos where id = ?", String::class.java, photoId) shouldBe "VERIFICATION"
                database.queryForObject("select target_id from stored_photos where id = ?", String::class.java, photoId) shouldBe verificationId
                onboardingCompleted(owner.id) shouldBe true
            }

            test("글과 사진을 모두 선택한 공약은 둘 다 보내야 하고 글만 선택한 공약에는 사진을 함께 보낼 수 없다") {
                val owner = user("owner")
                val groupId = group(owner)
                val bothPromiseId = promise(groupId, owner.id, today, verificationMethods = VerificationMethod.entries.toSet())
                val textPromiseId = promise(groupId, owner.id, today)
                val photoId = photo(owner.id)

                for ((promiseId, content) in listOf(bothPromiseId to null, textPromiseId to content)) {
                    val response = register(owner.id, promiseId, content, photoId)
                    response.status shouldBe 400
                    code(response) shouldBe "VERIFICATION_METHOD_MISMATCH"
                }
                storedVerificationCount() shouldBe 0L
                database.queryForObject("select target_id from stored_photos where id = ?", String::class.java, photoId) shouldBe null

                register(owner.id, bothPromiseId, content, photoId).status shouldBe 201
                database.queryForObject("select content from verifications", String::class.java) shouldBe content
            }

            test("연결할 수 없는 사진이면 인증 저장과 온보딩 완료를 함께 되돌리고 같은 사진을 두 인증에 쓸 수 없다") {
                val owner = user("owner")
                val friend = user("friend")
                val promiseId = promise(group(owner, friend), owner.id, today, verificationMethods = setOf(VerificationMethod.PHOTO))
                val rejectedPhotos = listOf(
                    photo(friend.id) to "PHOTO_NOT_FOUND",
                    "missing-photo" to "PHOTO_NOT_FOUND",
                    photo(owner.id, uploaded = false) to "PHOTO_NOT_UPLOADED",
                )

                for ((photoId, errorCode) in rejectedPhotos) {
                    code(register(owner.id, promiseId, null, photoId)) shouldBe errorCode
                }
                storedVerificationCount() shouldBe 0L
                onboardingCompleted(owner.id) shouldBe false

                val photoId = photo(owner.id)
                register(owner.id, promiseId, null, photoId).status shouldBe 201
                val response = register(owner.id, promiseId, null, photoId)
                response.status shouldBe 409
                code(response) shouldBe "PHOTO_ALREADY_ATTACHED"
                storedVerificationCount() shouldBe 1L
            }

            test("글과 사진을 함께 고른 공약은 글만 보내면 인증 방식 불일치로 거절한다") {
                val owner = user("owner")
                val promiseId = promise(group(owner), owner.id, today, verificationMethods = VerificationMethod.entries.toSet())

                val response = register(owner.id, promiseId)

                response.status shouldBe 400
                code(response) shouldBe "VERIFICATION_METHOD_MISMATCH"
                storedVerificationCount() shouldBe 0L
                onboardingCompleted(owner.id) shouldBe false
            }

            test("다른 회원의 공약에는 같은 모임 참여자도 인증할 수 없다") {
                val owner = user("owner")
                val friend = user("friend")
                val outsider = user("outsider")
                val promiseId = promise(group(owner, friend), owner.id, today)

                for (userId in listOf(friend.id, outsider.id)) {
                    val response = register(userId, promiseId)
                    response.status shouldBe 403
                    code(response) shouldBe "FORBIDDEN"
                }
                storedVerificationCount() shouldBe 0L
            }

            test("모임을 나간 회원은 자기 공약에도 인증할 수 없다") {
                val owner = user("owner")
                val groupId = group(owner)
                val promiseId = promise(groupId, owner.id, today)
                removeMembership(groupId, owner.id)

                val response = register(owner.id, promiseId)
                response.status shouldBe 403
                code(response) shouldBe "FORBIDDEN"
                storedVerificationCount() shouldBe 0L
            }

            test("종료된 모임의 공약에는 인증할 수 없다") {
                val owner = user("owner")
                val groupId = group(owner)
                val promiseId = promise(groupId, owner.id, today)
                transaction.executeWithoutResult { entityManager.find(Group::class.java, groupId).markAsEnded(clock.instant()) }

                val response = register(owner.id, promiseId)
                response.status shouldBe 409
                code(response) shouldBe "GROUP_ENDED"
                storedVerificationCount() shouldBe 0L
            }

            test("삭제된 공약과 없는 공약, 삭제된 모임의 공약은 404로 응답한다") {
                val owner = user("owner")
                val groupId = group(owner)
                val deletedPromiseId = promise(groupId, owner.id, today)
                transaction.executeWithoutResult { entityManager.remove(entityManager.find(Promise::class.java, deletedPromiseId)) }
                code(register(owner.id, deletedPromiseId)) shouldBe "PROMISE_NOT_FOUND"
                // ID의 TSID 형식은 따로 검증하지 않고 없는 공약으로 응답한다.
                code(register(owner.id, "not-tsid")) shouldBe "PROMISE_NOT_FOUND"

                val promiseId = promise(groupId, owner.id, today)
                transaction.executeWithoutResult { entityManager.remove(entityManager.find(Group::class.java, groupId)) }
                val response = register(owner.id, promiseId)
                response.status shouldBe 404
                code(response) shouldBe "GROUP_NOT_FOUND"
                storedVerificationCount() shouldBe 0L
            }

            test("로그인하지 않았거나 토큰의 회원이 없으면 401로 응답하고 인증을 저장하지 않는다") {
                val owner = user("owner")
                val promiseId = promise(group(owner), owner.id, today)

                register(null, promiseId).status shouldBe 401
                register("missing-user", promiseId).status shouldBe 401
                storedVerificationCount() shouldBe 0L
            }

            test("인증 내용은 앞뒤 공백을 뺀 15자부터 300자까지 받고 이모지도 한 글자로 센다") {
                val owner = user("owner")
                val promiseId = promise(group(owner), owner.id, today)
                val emoji = "🙂"

                for (invalidContent in listOf("가".repeat(14), "  ${emoji.repeat(14)}  ", "가".repeat(301), emoji.repeat(301), " ".repeat(30), "")) {
                    val response = register(owner.id, promiseId, invalidContent)
                    response.status shouldBe 400
                    code(response) shouldBe "INVALID_INPUT"
                }
                for (body in listOf(emptyMap<String, String?>(), mapOf("content" to null))) {
                    call(HttpMethod.POST, verificationPath(promiseId), owner.id, body).status shouldBe 400
                }
                storedVerificationCount() shouldBe 0L

                for (validContent in listOf("가".repeat(15), emoji.repeat(15), "가".repeat(300), emoji.repeat(300), "  " + "가".repeat(300) + "\n")) {
                    register(owner.id, promiseId, validContent).status shouldBe 201
                }
                database.queryForList("select char_length(content) from verifications order by 1", Int::class.java) shouldBe listOf(15, 15, 300, 300, 300)
            }

            test("모임 다음 공약 순서로 잠그고 잠금을 기다리는 동안 자정이 지나도 요청에 진입한 날짜로 인증한다") {
                clock.reset(Instant.parse("2026-12-12T14:59:59.999999Z"))
                val owner = user("owner")
                val groupId = group(owner)
                val promiseId = promise(groupId, owner.id, today.minusDays(2), today)
                val executor = Executors.newSingleThreadExecutor()
                try {
                    val waitingRequest = transaction.execute {
                        database.execute("set local lock_timeout = '3s'")
                        entityManager.find(Group::class.java, groupId, LockModeType.PESSIMISTIC_WRITE)
                        val response = executor.submit(Callable { register(owner.id, promiseId) })
                        awaitGroupLockWaiter()

                        // 인증이 공약부터 잠갔다면 여기서 서로 기다린다. 같은 순서라면 바로 공약 잠금을 얻는다.
                        entityManager.find(Promise::class.java, promiseId, LockModeType.PESSIMISTIC_WRITE)
                        clock.advance(Duration.ofSeconds(1))
                        response
                    }
                    val response = waitingRequest.get(10, TimeUnit.SECONDS)
                    response.status shouldBe 201
                    data(response).path("verificationDate").asString() shouldBe "2026-12-12"
                    database.queryForObject("select verified_at from verifications", Instant::class.java) shouldBe Instant.parse("2026-12-12T14:59:59.999999Z")
                    code(register(owner.id, promiseId)) shouldBe "VERIFICATION_OUTSIDE_PROMISE_PERIOD"
                } finally {
                    executor.shutdownNow()
                }
            }

            test("잠금을 기다리는 사이 공약이 삭제되거나 모임이 종료되면 인증을 저장하지 않는다") {
                val owner = user("owner")
                val groupId = group(owner)
                val deletedPromiseId = promise(groupId, owner.id, today)
                val promiseId = promise(groupId, owner.id, today)
                val executor = Executors.newSingleThreadExecutor()
                try {
                    val deletedPromiseRequest = transaction.execute {
                        entityManager.find(Group::class.java, groupId, LockModeType.PESSIMISTIC_WRITE)
                        val response = executor.submit(Callable { register(owner.id, deletedPromiseId) })
                        awaitGroupLockWaiter()
                        entityManager.remove(entityManager.find(Promise::class.java, deletedPromiseId))
                        response
                    }
                    code(deletedPromiseRequest.get(10, TimeUnit.SECONDS)) shouldBe "PROMISE_NOT_FOUND"

                    val endedGroupRequest = transaction.execute {
                        val group = entityManager.find(Group::class.java, groupId, LockModeType.PESSIMISTIC_WRITE)
                        val response = executor.submit(Callable { register(owner.id, promiseId) })
                        awaitGroupLockWaiter()
                        group.markAsEnded(clock.instant())
                        response
                    }
                    code(endedGroupRequest.get(10, TimeUnit.SECONDS)) shouldBe "GROUP_ENDED"
                    storedVerificationCount() shouldBe 0L
                    onboardingCompleted(owner.id) shouldBe false
                } finally {
                    executor.shutdownNow()
                }
            }
        }

        test("공약 인증 수만 반환하고 생성 시각이나 삭제 정책은 노출하지 않는다") {
            val owner = user("owner")
            val promiseId = promise(group(owner), owner.id)
            verification(promiseId)
            verification(promiseId)

            val response = mockMvc.perform(get(countPath(promiseId)).with(jwt().jwt { it.subject(owner.id) })).andReturn().response
            response.status shouldBe 200
            val data = jsonMapper.readTree(response.contentAsByteArray).path("data")
            data.path("verificationCount").asLong() shouldBe 2L
            data.size() shouldBe 1
        }

        test("인증이 없는 공약의 인증 수는 0이다") {
            val owner = user("owner")
            val promiseId = promise(group(owner), owner.id)

            count(owner.id, promiseId) shouldBe 0L
        }

        test("삭제한 인증과 다른 공약의 인증은 합산하지 않는다") {
            val owner = user("owner")
            val groupId = group(owner)
            val promiseId = promise(groupId, owner.id)
            val otherPromiseId = promise(groupId, owner.id)
            verification(promiseId)
            val deletedVerification = verification(promiseId)
            verification(otherPromiseId)
            transaction.executeWithoutResult { entityManager.remove(entityManager.find(Verification::class.java, deletedVerification)) }

            count(owner.id, promiseId) shouldBe 1L
        }

        test("같은 모임 참여자는 다른 회원 공약의 인증 수도 조회할 수 있다") {
            val owner = user("owner")
            val member = user("member")
            val promiseId = promise(group(owner, member), owner.id)
            verification(promiseId)

            count(member.id, promiseId) shouldBe 1L
        }

        test("모임 참여자가 아니거나 없는 공약이면 404로 응답한다") {
            val owner = user("owner")
            val outsider = user("outsider")
            val promiseId = promise(group(owner), owner.id)

            mockMvc.perform(get(countPath(promiseId)).with(jwt().jwt { it.subject(outsider.id) })).andReturn().response.status shouldBe 404
            mockMvc.perform(get(countPath("missing")).with(jwt().jwt { it.subject(owner.id) })).andReturn().response.status shouldBe 404
        }

        test("인증이 없거나 JWT의 회원이 존재하지 않으면 401로 응답한다") {
            val owner = user("owner")
            val promiseId = promise(group(owner), owner.id)

            mockMvc.perform(get(countPath(promiseId))).andReturn().response.status shouldBe 401
            mockMvc.perform(get(countPath(promiseId)).with(jwt().jwt { it.subject("missing-user") })).andReturn().response.status shouldBe 401
        }

        test("조회 회원의 모임 참여가 삭제되면 인증 수를 조회할 수 없다") {
            val owner = user("owner")
            val member = user("member")
            val groupId = group(owner, member)
            val promiseId = promise(groupId, owner.id)
            removeMembership(groupId, member.id)

            mockMvc.perform(get(countPath(promiseId)).with(jwt().jwt { it.subject(member.id) })).andReturn().response.status shouldBe 404
        }

        test("작성자의 모임 참여가 삭제되면 다른 참여자도 해당 공약의 인증 수를 조회할 수 없다") {
            val owner = user("owner")
            val member = user("member")
            val groupId = group(owner, member)
            val promiseId = promise(groupId, owner.id)
            removeMembership(groupId, owner.id)

            mockMvc.perform(get(countPath(promiseId)).with(jwt().jwt { it.subject(member.id) })).andReturn().response.status shouldBe 404
        }

        test("모임이 삭제되면 공약의 인증 수를 조회할 수 없다") {
            val owner = user("owner")
            val groupId = group(owner)
            val promiseId = promise(groupId, owner.id)
            transaction.executeWithoutResult { entityManager.remove(entityManager.find(Group::class.java, groupId)) }

            mockMvc.perform(get(countPath(promiseId)).with(jwt().jwt { it.subject(owner.id) })).andReturn().response.status shouldBe 404
        }

        test("종료된 모임의 현재 참여자는 인증 수를 계속 조회할 수 있다") {
            val owner = user("owner")
            val groupId = group(owner)
            val promiseId = promise(groupId, owner.id)
            verification(promiseId)
            transaction.executeWithoutResult { entityManager.find(Group::class.java, groupId).markAsEnded(Instant.now()) }

            count(owner.id, promiseId) shouldBe 1L
        }

        test("삭제된 공약의 인증 수는 일반 공약 API로 조회할 수 없다") {
            val owner = user("owner")
            val promiseId = promise(group(owner), owner.id)
            verification(promiseId)
            mockMvc.perform(delete("/api/v1/promises/$promiseId").with(jwt().jwt { it.subject(owner.id) })).andReturn().response.status shouldBe 200

            mockMvc.perform(get(countPath(promiseId)).with(jwt().jwt { it.subject(owner.id) })).andReturn().response.status shouldBe 404
        }
    }

    private fun count(
        userId: String,
        promiseId: String,
    ): Long {
        val response = mockMvc.perform(get(countPath(promiseId)).with(jwt().jwt { it.subject(userId) })).andReturn().response
        response.status shouldBe 200

        return jsonMapper.readTree(response.contentAsByteArray).path("data").path("verificationCount").asLong()
    }

    private fun countPath(
        promiseId: String,
    ): String {
        return "/api/v1/promises/$promiseId/verifications/count"
    }

    private fun register(
        userId: String?,
        promiseId: String,
        content: String? = this.content,
        photoId: String? = null,
    ): MockHttpServletResponse {
        return call(HttpMethod.POST, verificationPath(promiseId), userId, CreateVerificationRequest(content, photoId))
    }

    // 업로드까지 끝난 사진 기록을 사진 API를 거치지 않고 만든다.
    private fun photo(
        uploaderUserId: String,
        uploaded: Boolean = true,
    ): String {
        return transaction.execute {
            val storedPhoto = StoredPhoto.create(uploaderUserId, PhotoContentType.JPEG, 1_000, clock.instant())
            if (uploaded) {
                storedPhoto.markUploaded()
            }
            entityManager.persist(storedPhoto)
            storedPhoto.id
        }
    }

    private fun verificationPath(
        promiseId: String,
    ): String {
        return "/api/v1/promises/$promiseId/verifications"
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

    private fun onboardingCompleted(
        userId: String,
    ): Boolean {
        return database.queryForObject("select onboarding_completed from users where id = ?", Boolean::class.java, userId)!!
    }

    private fun storedVerificationCount(): Long {
        return database.queryForObject("select count(*) from verifications", Long::class.java)!!
    }

    private fun awaitGroupLockWaiter() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
        while (System.nanoTime() < deadline) {
            // 통계 스냅샷을 비워 다른 연결의 새 잠금 대기를 실제 PostgreSQL에서 관찰한다.
            database.execute("select pg_stat_clear_snapshot()")
            val waiting = database.queryForObject(
                "select count(*) from pg_stat_activity where pid <> pg_backend_pid() and wait_event_type = 'Lock' and query like '%groups%'",
                Long::class.java,
            )!!
            if (waiting > 0) {
                return
            }
            Thread.sleep(20)
        }
        error("인증 등록 요청이 모임 행의 잠금을 기다리지 않았습니다.")
    }

    private fun user(
        nickname: String,
        timeZone: ZoneId? = null,
    ): User {
        return transaction.execute {
            val user = User.create(SocialProvider.GOOGLE, nickname, nickname)
            timeZone?.let(user::updateTimeZone)
            entityManager.persist(user)
            user
        }
    }

    private fun group(
        vararg users: User,
    ): String {
        return transaction.execute {
            val group = Group.create("모임", "ABC12345", 10)
            entityManager.persist(group)
            users.forEach { entityManager.persist(GroupMember.create(group.id, it.id)) }
            group.id
        }
    }

    private fun promise(
        groupId: String,
        userId: String,
        startsOn: LocalDate = LocalDate.now(ZoneOffset.UTC),
        endsOn: LocalDate = startsOn.plusDays(6),
        verificationMethods: Set<VerificationMethod> = setOf(VerificationMethod.TEXT),
    ): String {
        return transaction.execute {
            val membership = entityManager.createQuery("from GroupMember where groupId = :groupId and userId = :userId", GroupMember::class.java)
                .setParameter("groupId", groupId).setParameter("userId", userId).singleResult
            val promise = Promise.create(membership.id, "책 읽기", 7, 1, startsOn, endsOn, startsOn, verificationMethods)
            entityManager.persist(promise)
            promise.id
        }
    }

    private fun verification(
        promiseId: String,
        recordedAt: Instant = Instant.now(),
    ): String {
        return transaction.execute {
            val verificationDate = recordedAt.atZone(ZoneId.of("Asia/Seoul")).toLocalDate()
            val verification = Verification.create(promiseId, "오늘의 책 읽기 실천 인증 내용입니다.", recordedAt, verificationDate)
            entityManager.persist(verification)
            verification.id
        }
    }

    private fun removeMembership(
        groupId: String,
        userId: String,
    ) {
        transaction.executeWithoutResult {
            val membership = entityManager.createQuery("from GroupMember where groupId = :groupId and userId = :userId", GroupMember::class.java)
                .setParameter("groupId", groupId).setParameter("userId", userId).singleResult
            entityManager.remove(membership)
        }
    }
}
