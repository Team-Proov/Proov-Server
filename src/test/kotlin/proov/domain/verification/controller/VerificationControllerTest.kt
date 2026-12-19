package proov.domain.verification.controller

import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import jakarta.persistence.EntityManagerFactory
import jakarta.persistence.LockModeType
import org.hibernate.SessionFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.transaction.support.TransactionTemplate
import proov.common.IntegrationSpec
import proov.config.AdjustableClock
import proov.config.AdjustableClockConfig
import proov.config.FakeS3Config
import proov.domain.cheer.entity.Cheer
import proov.domain.cheer.enums.CheerType
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.promise.entity.Promise
import proov.domain.promise.enums.VerificationMethod
import proov.domain.s3.entity.StoredPhoto
import proov.domain.s3.enums.PhotoContentType
import proov.domain.s3.enums.PhotoTargetType
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.verification.entity.Verification
import proov.fixtures.createVerificationRequestFixture
import proov.fixtures.groupFixture
import proov.fixtures.groupMemberFixture
import proov.fixtures.promiseCheerFixture
import proov.fixtures.promiseFixture
import proov.fixtures.userFixture
import proov.fixtures.verificationCheerFixture
import proov.fixtures.verificationFixture
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@ApplyExtension(SpringExtension::class)
@Import(AdjustableClockConfig::class, FakeS3Config::class)
@TestPropertySource(properties = ["proov.s3.bucket=proov-test-photos"])
class VerificationControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val transaction: TransactionTemplate,
    @Autowired private val entityManager: EntityManager,
    @Autowired private val entityManagerFactory: EntityManagerFactory,
    @Autowired private val database: JdbcTemplate,
    @Autowired private val clock: AdjustableClock,
) : IntegrationSpec() {
    private val today = LocalDate.of(2026, 12, 12)
    private val content = "오늘도 약속한 만큼 책을 읽고 기록을 남겼어요."
    private val myVerificationsPath = "/api/v1/users/me/verifications"
    private var groupSequence = 0

    init {
        beforeEach {
            groupSequence = 0
            clock.reset(Instant.parse("2026-12-12T03:00:00Z"))
        }

        context("공약 인증 목록의 응원 전송 상태") {
            test("내 응원만 인증별로 표시하고 공약 직접 응원과 다른 회원의 전송은 섞지 않는다") {
                val owner = user("owner")
                val viewer = user("viewer")
                val anotherViewer = user("another")
                val promiseId = promise(group(owner, viewer, anotherViewer), owner.id, today)
                val firstId = verification(promiseId)
                val secondId = verification(promiseId)
                transaction.executeWithoutResult {
                    val first = entityManager.find(Verification::class.java, firstId)
                    val second = entityManager.find(Verification::class.java, secondId)
                    entityManager.persist(verificationCheerFixture(viewer.id, first, CheerType.CHEER_UP, clock.instant()))
                    entityManager.persist(verificationCheerFixture(anotherViewer.id, second, CheerType.GREAT_JOB, clock.instant()))
                    entityManager.persist(promiseCheerFixture(viewer.id, promiseId, CheerType.CHEER_UP, clock.instant()))
                }

                val records = data(call(HttpMethod.GET, verificationPath(promiseId), viewer.id)).path("records")
                records.associate { it.path("verificationId").asString() to it.path("cheered").asBoolean() } shouldBe mapOf(firstId to true, secondId to false)

                clock.advance(Duration.ofDays(1))
                // 인증 응원은 한 번뿐이라 날짜가 바뀌어도 보낸 상태가 남는다.
                val nextDay = data(call(HttpMethod.GET, verificationPath(promiseId), viewer.id)).path("records")
                nextDay.associate { it.path("verificationId").asString() to it.path("cheered").asBoolean() } shouldBe mapOf(firstId to true, secondId to false)
            }
        }

        context("인증 등록 API") {
            test("공약 기간 밖 등록은 인증 집계 조회와 INSERT 전에 거절한다") {
                val owner = user("owner")
                val promiseId = promise(group(owner), owner.id, today.plusDays(1))

                val response = withQueryCount(5L) { register(owner.id, promiseId, content) }

                code(response) shouldBe "VERIFICATION_OUTSIDE_PROMISE_PERIOD"
                storedVerificationCount() shouldBe 0L
            }

            test("인증 ID와 공약, 요청 시각, 작성자 시간대 날짜를 반환하고 앞뒤 공백을 뺀 내용을 저장한다") {
                clock.reset(Instant.parse("2026-12-12T03:00:00.123456789Z"))
                val owner = user("owner")
                val groupId = group(owner)
                val promiseId = promise(groupId, owner.id)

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
                val promiseId = promise(group(owner), owner.id)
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
                val promiseId = promise(group(owner), owner.id)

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

                register(owner.id, promise(groupId, owner.id)).status shouldBe 201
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
                val promiseId = promise(group(owner), owner.id)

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
                val promiseId = promise(groupId, owner.id)
                removeMembership(groupId, owner.id)

                val response = register(owner.id, promiseId)
                response.status shouldBe 403
                code(response) shouldBe "FORBIDDEN"
                storedVerificationCount() shouldBe 0L
            }

            test("종료된 모임의 공약에는 인증할 수 없다") {
                val owner = user("owner")
                val groupId = group(owner)
                val promiseId = promise(groupId, owner.id)
                transaction.executeWithoutResult { entityManager.find(Group::class.java, groupId).markAsEnded(clock.instant()) }

                val response = register(owner.id, promiseId)
                response.status shouldBe 409
                code(response) shouldBe "GROUP_ENDED"
                storedVerificationCount() shouldBe 0L
            }

            test("삭제된 공약과 없는 공약, 삭제된 모임의 공약은 404로 응답한다") {
                val owner = user("owner")
                val groupId = group(owner)
                val deletedPromiseId = promise(groupId, owner.id)
                transaction.executeWithoutResult { entityManager.remove(entityManager.find(Promise::class.java, deletedPromiseId)) }
                code(register(owner.id, deletedPromiseId)) shouldBe "PROMISE_NOT_FOUND"
                // ID의 TSID 형식은 따로 검증하지 않고 없는 공약으로 응답한다.
                code(register(owner.id, "not-tsid")) shouldBe "PROMISE_NOT_FOUND"

                val promiseId = promise(groupId, owner.id)
                transaction.executeWithoutResult { entityManager.remove(entityManager.find(Group::class.java, groupId)) }
                val response = register(owner.id, promiseId)
                response.status shouldBe 404
                code(response) shouldBe "GROUP_NOT_FOUND"
                storedVerificationCount() shouldBe 0L
            }

            test("로그인하지 않았거나 토큰의 회원이 없으면 401로 응답하고 인증을 저장하지 않는다") {
                val owner = user("owner")
                val promiseId = promise(group(owner), owner.id)

                register(null, promiseId).status shouldBe 401
                register("missing-user", promiseId).status shouldBe 401
                storedVerificationCount() shouldBe 0L
            }

            test("인증 내용은 앞뒤 공백을 뺀 15자부터 300자까지 받고 이모지도 한 글자로 센다") {
                val owner = user("owner")
                val promiseId = promise(group(owner), owner.id)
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
                val deletedPromiseId = promise(groupId, owner.id)
                val promiseId = promise(groupId, owner.id)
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

        context("공약 인증 내역 조회 API") {
            test("같은 모임 참여자에게 인증 내용과 시각, 날짜, 받은 응원을 최근에 남긴 순서로 반환한다") {
                val owner = user("owner")
                val friend = user("friend")
                val promiseId = createRecordQueryPromise(group(owner, friend), owner.id)
                val olderVerificationId = verification(promiseId, clock.instant().minusSeconds(60))
                val newerVerificationId = verification(promiseId)
                cheer(friend.id, newerVerificationId, CheerType.CHEER_UP)

                val response = getPage(verificationPath(promiseId), friend.id)
                response.status shouldBe 200
                val page = data(response)
                page.properties().map { it.key }.toSet() shouldBe setOf("records", "nextCursor")
                page.path("nextCursor").isNull shouldBe true
                recordIds(page) shouldBe listOf(newerVerificationId, olderVerificationId)

                val record = page.path("records")[0]
                record.properties().map { it.key }.toSet() shouldBe setOf("verificationId", "content", "photo", "recordedAt", "verificationDate", "cheers", "cheered")
                record.path("content").asString() shouldBe content
                record.path("recordedAt").asString() shouldBe "2026-12-12T03:00:00Z"
                record.path("verificationDate").asString() shouldBe "2026-12-12"
                record.path("cheers").single().properties().map { it.key }.toSet() shouldBe setOf("cheerType", "count")
            }

            test("인증을 최근에 등록한 순서로 정렬하고 커서로 겹치거나 빠지지 않게 이어 읽는다") {
                val owner = user("owner")
                val promiseId = createRecordQueryPromise(group(owner), owner.id)

                // ID는 등록한 순서로 커진다. 같은 시각에 등록한 인증도 ID로 순서가 정해진다.
                val expectedIds = (1..5).map { verification(promiseId) }.reversed()

                val firstPage = data(getPage(verificationPath(promiseId), owner.id, size = "2"))
                recordIds(firstPage) shouldBe expectedIds.take(2)

                // 커서는 따로 만든 값이 아니라 이 페이지 마지막 인증의 ID다.
                firstPage.path("nextCursor").asString() shouldBe expectedIds[1]

                // 첫 페이지를 읽은 뒤 새 인증이 생겨도 다음 페이지의 시작 위치는 밀리지 않는다.
                verification(promiseId)
                val secondPage = data(getPage(verificationPath(promiseId), owner.id, firstPage.path("nextCursor").asString(), "2"))
                recordIds(secondPage) shouldBe expectedIds.subList(2, 4)
                val lastPage = data(getPage(verificationPath(promiseId), owner.id, secondPage.path("nextCursor").asString(), "2"))
                recordIds(lastPage) shouldBe expectedIds.drop(4)
                lastPage.path("nextCursor").isNull shouldBe true
            }

            test("size를 생략하면 20건을 읽고 1건부터 100건까지 요청할 수 있다") {
                val owner = user("owner")
                val promiseId = createRecordQueryPromise(group(owner), owner.id)
                repeat(21) { verification(promiseId, clock.instant().minusSeconds(it.toLong())) }

                val defaultPage = data(getPage(verificationPath(promiseId), owner.id))
                defaultPage.path("records").size() shouldBe 20
                defaultPage.path("nextCursor").isNull shouldBe false
                data(getPage(verificationPath(promiseId), owner.id, size = "1")).path("records").size() shouldBe 1
                data(getPage(verificationPath(promiseId), owner.id, size = "100")).path("records").size() shouldBe 21
            }

            test("인증마다 받은 응원을 유형별로 세어 응원 카드 순서로 담고 삭제된 응원과 공약에 보낸 응원은 제외한다") {
                val owner = user("owner")
                val friend = user("friend")
                val anotherFriend = user("another")
                val promiseId = createRecordQueryPromise(group(owner, friend, anotherFriend), owner.id)
                verification(promiseId, clock.instant().minusSeconds(1))
                val cheeredVerificationId = verification(promiseId)
                cheer(friend.id, cheeredVerificationId, CheerType.CHEER_UP)
                cheer(friend.id, cheeredVerificationId, CheerType.GREAT_JOB)
                cheer(anotherFriend.id, cheeredVerificationId, CheerType.GREAT_JOB)
                val deletedCheerId = cheer(anotherFriend.id, cheeredVerificationId, CheerType.KEEP_GOING)
                transaction.executeWithoutResult {
                    entityManager.remove(entityManager.find(Cheer::class.java, deletedCheerId))
                    entityManager.persist(promiseCheerFixture(friend.id, promiseId, CheerType.CONGRATULATIONS, clock.instant()))
                }

                val records = data(getPage(verificationPath(promiseId), owner.id)).path("records")
                records[0].path("cheers").values().map { it.path("cheerType").asString() } shouldBe listOf("GREAT_JOB", "CHEER_UP")
                records[0].path("cheers").values().map { it.path("count").asLong() } shouldBe listOf(2L, 1L)
                records[1].path("cheers").isEmpty shouldBe true
            }

            test("인증 날짜는 등록할 때 작성자 시간대로 정한 값을 보여 주고 작성자가 시간대를 옮겨도 바뀌지 않는다") {
                clock.reset(Instant.parse("2026-12-12T22:59:59Z"))
                val romeOwner = user("rome", ZoneId.of("Europe/Rome"))
                val seoulFriend = user("seoul")
                val promiseId = createRecordQueryPromise(group(romeOwner, seoulFriend), romeOwner.id)

                // 로마의 12일 23:59:59와 13일 0시에 한 건씩 등록한다. 조회하는 친구가 있는 서울은 두 시각 모두 13일 아침이다.
                registerForRecordQuery(romeOwner.id, promiseId)
                clock.advance(Duration.ofSeconds(1))
                registerForRecordQuery(romeOwner.id, promiseId)
                verifiedDates(data(getPage(verificationPath(promiseId), seoulFriend.id))) shouldBe listOf("2026-12-13", "2026-12-12")

                transaction.executeWithoutResult { entityManager.find(User::class.java, romeOwner.id).updateTimeZone(ZoneId.of("Asia/Seoul")) }
                verifiedDates(data(getPage(verificationPath(promiseId), seoulFriend.id))) shouldBe listOf("2026-12-13", "2026-12-12")
                val myRecords = data(getPage(myVerificationsPath, romeOwner.id)).path("promises")[0]
                verifiedDates(myRecords) shouldBe listOf("2026-12-13", "2026-12-12")
            }

            test("모임 밖 회원과 없는 공약은 같은 404로 응답하고 참여가 끝난 회원에게도 내역을 숨긴다") {
                val owner = user("owner")
                val friend = user("friend")
                val outsider = user("outsider")
                val groupId = group(owner, friend)
                val promiseId = createRecordQueryPromise(groupId, owner.id)
                verification(promiseId)

                for ((userId, targetPromiseId) in listOf(outsider.id to promiseId, owner.id to "not-tsid")) {
                    val response = getPage(verificationPath(targetPromiseId), userId)
                    response.status shouldBe 404
                    code(response) shouldBe "PROMISE_NOT_FOUND"
                }
                removeMembership(groupId, friend.id)
                code(getPage(verificationPath(promiseId), friend.id)) shouldBe "PROMISE_NOT_FOUND"

                // 작성자가 모임을 나가면 남은 참여자와 작성자 모두 그 공약의 내역을 볼 수 없다.
                val remainingMember = user("remaining")
                transaction.executeWithoutResult { entityManager.persist(groupMemberFixture(groupId, remainingMember.id)) }
                removeMembership(groupId, owner.id)
                code(getPage(verificationPath(promiseId), remainingMember.id)) shouldBe "PROMISE_NOT_FOUND"
                code(getPage(verificationPath(promiseId), owner.id)) shouldBe "PROMISE_NOT_FOUND"
            }

            test("종료된 모임의 내역은 계속 조회할 수 있고 삭제된 인증과 삭제된 공약의 내역은 조회할 수 없다") {
                val owner = user("owner")
                val groupId = group(owner)
                val promiseId = createRecordQueryPromise(groupId, owner.id)
                val keptVerificationId = verification(promiseId, clock.instant().minusSeconds(1))
                val deletedVerificationId = verification(promiseId)
                transaction.executeWithoutResult {
                    entityManager.find(Group::class.java, groupId).markAsEnded(clock.instant())
                    entityManager.remove(entityManager.find(Verification::class.java, deletedVerificationId))
                }

                val response = getPage(verificationPath(promiseId), owner.id)
                response.status shouldBe 200
                recordIds(data(response)) shouldBe listOf(keptVerificationId)

                transaction.executeWithoutResult { entityManager.remove(entityManager.find(Promise::class.java, promiseId)) }
                code(getPage(verificationPath(promiseId), owner.id)) shouldBe "PROMISE_NOT_FOUND"
            }
        }

        context("나의 인증 기록 조회 API") {
            test("인증을 남긴 내 공약을 최근에 인증한 순서로 묶고 공약마다 전체 건수와 요청한 최신 세 건을 반환한다") {
                val owner = user("owner")
                val friend = user("friend")
                val groupId = group(owner, friend)
                val activePromiseId = createRecordQueryPromise(groupId, owner.id, "책 읽기")
                val quietPromiseId = createRecordQueryPromise(groupId, owner.id, "아침 달리기")
                createRecordQueryPromise(groupId, owner.id, "인증 없는 공약")

                // 오래된 인증부터 등록해 ID 순서와 시각 순서를 맞춘다. 목록은 최근 순으로 비교하도록 뒤집어 둔다.
                val quietVerificationIds = (11L downTo 10L).map { verification(quietPromiseId, clock.instant().minusSeconds(it)) }.reversed()
                val activeVerificationIds = (4L downTo 0L).map { verification(activePromiseId, clock.instant().minusSeconds(it)) }.reversed()
                verification(createRecordQueryPromise(groupId, friend.id, "친구 공약"))
                cheer(friend.id, activeVerificationIds.first(), CheerType.GREAT_JOB)

                val response = getPage(myVerificationsPath, owner.id, recordSize = "3")
                response.status shouldBe 200
                val page = data(response)
                page.properties().map { it.key }.toSet() shouldBe setOf("promises", "nextCursor")
                page.path("nextCursor").isNull shouldBe true
                promiseIds(page) shouldBe listOf(activePromiseId, quietPromiseId)

                val activeGroup = page.path("promises")[0]
                activeGroup.properties().map { it.key }.toSet() shouldBe setOf(
                    "promiseId", "promiseTitle", "groupId", "groupName", "verificationCount", "latestRecordedAt", "records", "nextRecordsCursor",
                )
                activeGroup.path("promiseTitle").asString() shouldBe "책 읽기"
                activeGroup.path("groupId").asString() shouldBe groupId
                activeGroup.path("groupName").asString() shouldBe "책 읽는 모임"
                activeGroup.path("verificationCount").asLong() shouldBe 5L
                activeGroup.path("latestRecordedAt").asString() shouldBe "2026-12-12T03:00:00Z"
                recordIds(activeGroup) shouldBe activeVerificationIds.take(3)
                activeGroup.path("nextRecordsCursor").isNull shouldBe false

                val latestRecord = activeGroup.path("records")[0]
                latestRecord.properties().map { it.key }.toSet() shouldBe setOf("verificationId", "content", "photo", "recordedAt", "verificationDate", "cheers", "cheered")
                latestRecord.path("verificationDate").asString() shouldBe "2026-12-12"
                latestRecord.path("cheers").single().path("cheerType").asString() shouldBe "GREAT_JOB"
                latestRecord.path("cheers").single().path("count").asLong() shouldBe 1L

                val quietGroup = page.path("promises")[1]
                quietGroup.path("verificationCount").asLong() shouldBe 2L
                recordIds(quietGroup) shouldBe quietVerificationIds
                quietGroup.path("nextRecordsCursor").isNull shouldBe true
            }

            test("recordSize로 선택한 건수를 넘으면 nextRecordsCursor로 이어 읽고 남은 인증이 없으면 커서가 없다") {
                val owner = user("owner")
                val groupId = group(owner)
                val longPromiseId = createRecordQueryPromise(groupId, owner.id)
                val shortPromiseId = createRecordQueryPromise(groupId, owner.id)
                (12L downTo 10L).forEach { verification(shortPromiseId, clock.instant().minusSeconds(it)) }
                val longVerificationIds = (4L downTo 0L).map { verification(longPromiseId, clock.instant().minusSeconds(it)) }.reversed()

                val page = data(getPage(myVerificationsPath, owner.id, recordSize = "3"))
                promiseIds(page) shouldBe listOf(longPromiseId, shortPromiseId)
                val promises = page.path("promises")
                promises[1].path("records").size() shouldBe 3
                promises[1].path("nextRecordsCursor").isNull shouldBe true

                val nextRecordsCursor = promises[0].path("nextRecordsCursor").asString()
                val olderPage = data(getPage(verificationPath(longPromiseId), owner.id, nextRecordsCursor))
                recordIds(olderPage) shouldBe longVerificationIds.drop(3)
                olderPage.path("nextCursor").isNull shouldBe true
            }

            test("공약 묶음도 최근에 인증한 순서로 정렬하고 커서로 이어 읽는다") {
                val owner = user("owner")
                val groupId = group(owner)
                val createdPromiseIds = (1..4).map { createRecordQueryPromise(groupId, owner.id) }

                // 공약을 만든 순서대로 한 건씩 인증한다. 나중에 인증한 공약이 앞에 온다.
                val latestVerificationIds = createdPromiseIds.map { verification(it) }
                val expectedPromiseIds = createdPromiseIds.reversed()

                val firstPage = data(getPage(myVerificationsPath, owner.id, size = "2"))
                promiseIds(firstPage) shouldBe expectedPromiseIds.take(2)

                // 공약 묶음의 커서는 이 페이지 마지막 공약의 최신 인증 ID다.
                firstPage.path("nextCursor").asString() shouldBe latestVerificationIds.reversed()[1]
                val lastPage = data(getPage(myVerificationsPath, owner.id, firstPage.path("nextCursor").asString(), "2"))
                promiseIds(lastPage) shouldBe expectedPromiseIds.drop(2)
                lastPage.path("nextCursor").isNull shouldBe true
            }

            test("여러 모임의 기록을 함께 반환하고 끝난 공약과 종료된 모임의 기록도 포함한다") {
                val owner = user("owner")
                val ongoingGroupId = group(owner)
                val endedGroupId = group(owner)
                val finishedPromiseId = createRecordQueryPromise(ongoingGroupId, owner.id, "끝난 공약", today.minusDays(30), today.minusDays(10))
                val endedGroupPromiseId = createRecordQueryPromise(endedGroupId, owner.id)
                verification(finishedPromiseId, clock.instant().minus(Duration.ofDays(15)))
                verification(endedGroupPromiseId)
                transaction.executeWithoutResult { entityManager.find(Group::class.java, endedGroupId).markAsEnded(clock.instant()) }

                val page = data(getPage(myVerificationsPath, owner.id))
                promiseIds(page) shouldBe listOf(endedGroupPromiseId, finishedPromiseId)
                page.path("promises").values().map { it.path("groupId").asString() } shouldBe listOf(endedGroupId, ongoingGroupId)
            }

            test("공약별 인증 건수는 recordSize로 선택하고 생략하면 기본 20건을 반환한다") {
                val owner = user("owner")
                val promiseId = createRecordQueryPromise(group(owner), owner.id)
                val ids = (20L downTo 0L).map { verification(promiseId, clock.instant().minusSeconds(it)) }.reversed()

                val defaultRecords = data(getPage(myVerificationsPath, owner.id)).path("promises")[0]
                recordIds(defaultRecords) shouldBe ids.take(20)
                defaultRecords.path("nextRecordsCursor").isNull shouldBe false

                val smallerRecords = data(getPage(myVerificationsPath, owner.id, recordSize = "1")).path("promises")[0]
                recordIds(smallerRecords) shouldBe ids.take(1)
                val nextCursor = smallerRecords.path("nextRecordsCursor").asString()
                recordIds(data(getPage(verificationPath(promiseId), owner.id, nextCursor))) shouldBe ids.drop(1)

                // 공약별 건수의 상한은 기본값과 같은 20이다. 그보다 많이 읽으려면 nextRecordsCursor로 이어 읽는다.
                val largestRecords = data(getPage(myVerificationsPath, owner.id, recordSize = "20")).path("promises")[0]
                recordIds(largestRecords) shouldBe ids.take(20)

                for (recordSize in listOf("0", "21", "-1", "abc")) {
                    getPage(myVerificationsPath, owner.id, recordSize = recordSize).status shouldBe 400
                }
            }

            test("인증과 응원은 한 SQL로 조회하고 나의 여러 공약은 두 SQL로 묶어 조회한다") {
                val owner = user("owner")
                val friend = user("friend")
                val groupId = group(owner, friend)
                val promiseIds = (1..4).map { createRecordQueryPromise(groupId, owner.id) }
                promiseIds.forEach { promiseId ->
                    (0L..5L).forEach { offset ->
                        val verificationId = verification(promiseId, clock.instant().minusSeconds(offset))
                        CheerType.entries.forEach { cheer(friend.id, verificationId, it) }
                    }
                }

                // 회원 확인과 권한 확인, 인증과 받은 응원(내가 보냈는지 포함), 현재 페이지의 사진을 각각 한 번씩 읽는다.
                val promisePage = withQueryCount(4) { getPage(verificationPath(promiseIds.first()), owner.id, size = "2") }
                promisePage.status shouldBe 200
                val records = data(promisePage).path("records")
                records.size() shouldBe 2
                records.values().forEach { it.path("cheers").size() shouldBe 4 }

                // 회원 확인 1회 외에 공약 요약 1회와 모든 공약의 인증 및 응원 1회다. 공약 수에 따라 증가하지 않는다.
                val myPage = withQueryCount(4) { getPage(myVerificationsPath, owner.id, recordSize = "2") }
                myPage.status shouldBe 200
                data(myPage).path("promises").size() shouldBe 4
                data(myPage).path("promises").values().forEach {
                    it.path("records").size() shouldBe 2
                    it.path("verificationCount").asLong() shouldBe 6L
                }
            }

            test("나간 모임과 삭제된 모임, 삭제된 공약, 삭제된 인증의 기록은 제외한다") {
                val owner = user("owner")
                val keptGroupId = group(owner)
                val leftGroupId = group(owner)
                val deletedGroupId = group(owner)
                val keptPromiseId = createRecordQueryPromise(keptGroupId, owner.id)
                val deletedPromiseId = createRecordQueryPromise(keptGroupId, owner.id)
                val emptiedPromiseId = createRecordQueryPromise(keptGroupId, owner.id)
                val keptVerificationId = verification(keptPromiseId, clock.instant().minusSeconds(1))
                val deletedVerificationId = verification(keptPromiseId)
                val onlyVerificationId = verification(emptiedPromiseId)
                verification(deletedPromiseId)
                verification(createRecordQueryPromise(leftGroupId, owner.id))
                verification(createRecordQueryPromise(deletedGroupId, owner.id))
                transaction.executeWithoutResult {
                    entityManager.remove(entityManager.find(Verification::class.java, deletedVerificationId))
                    entityManager.remove(entityManager.find(Verification::class.java, onlyVerificationId))
                    entityManager.remove(entityManager.find(Promise::class.java, deletedPromiseId))
                    entityManager.remove(entityManager.find(Group::class.java, deletedGroupId))
                }
                removeMembership(leftGroupId, owner.id)

                val promiseVerifications = data(getPage(myVerificationsPath, owner.id)).path("promises").single()
                promiseVerifications.path("promiseId").asString() shouldBe keptPromiseId
                promiseVerifications.path("verificationCount").asLong() shouldBe 1L
                promiseVerifications.path("latestRecordedAt").asString() shouldBe "2026-12-12T02:59:59Z"
                recordIds(promiseVerifications) shouldBe listOf(keptVerificationId)
            }

            test("인증을 남긴 공약이 없으면 빈 목록을 반환하고 다른 회원의 인증은 섞지 않는다") {
                val owner = user("owner")
                val friend = user("friend")
                val groupId = group(owner, friend)
                createRecordQueryPromise(groupId, owner.id)
                verification(createRecordQueryPromise(groupId, friend.id))

                val page = data(getPage(myVerificationsPath, owner.id))
                page.path("promises").isEmpty shouldBe true
                page.path("nextCursor").isNull shouldBe true
                data(getPage(myVerificationsPath, friend.id)).path("promises").size() shouldBe 1
            }
        }

        context("인증 상세 조회 API") {
            test("인증 내용과 공약, 모임, 작성자, 받은 응원을 반환하고 작성자에게만 isMine이 true다") {
                val owner = user("owner")
                val friend = user("friend")
                val groupId = group(owner, friend)
                val promiseId = createRecordQueryPromise(groupId, owner.id, "아침 달리기")
                val verificationId = verification(promiseId)
                cheer(friend.id, verificationId, CheerType.CHEER_UP)
                cheer(friend.id, verificationId, CheerType.GREAT_JOB)

                val response = getVerification(verificationId, owner.id)
                response.status shouldBe 200
                val detail = data(response)
                detail.properties().map { it.key }.toSet() shouldBe setOf(
                    "verificationId", "promiseId", "promiseTitle", "groupId", "groupName", "ownerNickname", "isMine",
                    "content", "photo", "recordedAt", "verificationDate", "cheers", "cheered",
                )
                detail.path("verificationId").asString() shouldBe verificationId
                detail.path("promiseId").asString() shouldBe promiseId
                detail.path("promiseTitle").asString() shouldBe "아침 달리기"
                detail.path("groupId").asString() shouldBe groupId
                detail.path("groupName").asString() shouldBe "책 읽는 모임"
                detail.path("ownerNickname").asString() shouldBe "owner"
                detail.path("isMine").asBoolean() shouldBe true
                detail.path("content").asString() shouldBe content
                detail.path("recordedAt").asString() shouldBe "2026-12-12T03:00:00Z"
                detail.path("verificationDate").asString() shouldBe "2026-12-12"
                detail.path("cheers").values().map { it.path("cheerType").asString() } shouldBe listOf("GREAT_JOB", "CHEER_UP")
                detail.path("cheers").values().map { it.path("count").asLong() } shouldBe listOf(1L, 1L)

                val friendView = data(getVerification(verificationId, friend.id))
                friendView.path("isMine").asBoolean() shouldBe false
                friendView.path("ownerNickname").asString() shouldBe "owner"
            }

            test("내가 이 인증에 응원했을 때만 cheered가 true이고 날짜가 지나도 유지된다") {
                val owner = user("owner")
                val friend = user("friend")
                val anotherFriend = user("another")
                val promiseId = createRecordQueryPromise(group(owner, friend, anotherFriend), owner.id)
                val verificationId = verification(promiseId)
                cheer(friend.id, verificationId, CheerType.CHEER_UP)

                data(getVerification(verificationId, friend.id)).path("cheered").asBoolean() shouldBe true
                data(getVerification(verificationId, anotherFriend.id)).path("cheered").asBoolean() shouldBe false

                clock.advance(Duration.ofDays(1))
                data(getVerification(verificationId, friend.id)).path("cheered").asBoolean() shouldBe true
            }

            test("삭제된 응원과 공약에 보낸 응원은 세지 않고 인증 날짜는 작성자가 시간대를 옮겨도 등록할 때 정한 값 그대로다") {
                clock.reset(Instant.parse("2026-12-12T22:59:59Z"))
                val owner = user("owner", ZoneId.of("Europe/Rome"))
                val friend = user("friend")
                val promiseId = createRecordQueryPromise(group(owner, friend), owner.id)
                registerForRecordQuery(owner.id, promiseId)
                val verificationId = recordIds(data(getPage(verificationPath(promiseId), owner.id))).single()
                cheer(friend.id, verificationId, CheerType.KEEP_GOING)
                val deletedCheerId = cheer(friend.id, verificationId, CheerType.KEEP_GOING)
                transaction.executeWithoutResult {
                    entityManager.remove(entityManager.find(Cheer::class.java, deletedCheerId))
                    entityManager.persist(promiseCheerFixture(friend.id, promiseId, CheerType.CONGRATULATIONS, clock.instant()))
                }

                val detail = data(getVerification(verificationId, friend.id))
                detail.path("cheers").single().path("cheerType").asString() shouldBe "KEEP_GOING"
                detail.path("cheers").single().path("count").asLong() shouldBe 1L

                // 작성자가 있던 로마는 12일 밤이고 조회한 친구가 있는 서울은 13일 아침이다.
                detail.path("verificationDate").asString() shouldBe "2026-12-12"
                transaction.executeWithoutResult { entityManager.find(User::class.java, owner.id).updateTimeZone(ZoneId.of("Asia/Seoul")) }
                data(getVerification(verificationId, friend.id)).path("verificationDate").asString() shouldBe "2026-12-12"
            }

            test("모임 밖 회원과 없는 인증은 같은 404로 응답하고 참여가 끝난 회원에게도 인증을 숨긴다") {
                val owner = user("owner")
                val friend = user("friend")
                val outsider = user("outsider")
                val groupId = group(owner, friend)
                val verificationId = verification(createRecordQueryPromise(groupId, owner.id))

                for ((userId, targetVerificationId) in listOf(outsider.id to verificationId, owner.id to "not-tsid")) {
                    val response = getVerification(targetVerificationId, userId)
                    response.status shouldBe 404
                    code(response) shouldBe "VERIFICATION_NOT_FOUND"
                }
                removeMembership(groupId, friend.id)
                code(getVerification(verificationId, friend.id)) shouldBe "VERIFICATION_NOT_FOUND"

                // 작성자가 모임을 나가면 남은 참여자와 작성자 모두 그 인증을 볼 수 없다.
                val remainingMember = user("remaining")
                transaction.executeWithoutResult { entityManager.persist(groupMemberFixture(groupId, remainingMember.id)) }
                removeMembership(groupId, owner.id)
                code(getVerification(verificationId, remainingMember.id)) shouldBe "VERIFICATION_NOT_FOUND"
                code(getVerification(verificationId, owner.id)) shouldBe "VERIFICATION_NOT_FOUND"
            }

            test("종료된 모임의 인증은 계속 조회할 수 있고 삭제된 인증과 공약, 모임의 인증은 조회할 수 없다") {
                val owner = user("owner")
                val groupId = group(owner)
                val promiseId = createRecordQueryPromise(groupId, owner.id)
                val verificationId = verification(promiseId)
                val deletedVerificationId = verification(promiseId)
                val deletedPromiseId = createRecordQueryPromise(groupId, owner.id)
                val deletedPromiseVerificationId = verification(deletedPromiseId)
                val deletedGroupId = group(owner)
                val deletedGroupVerificationId = verification(createRecordQueryPromise(deletedGroupId, owner.id))
                transaction.executeWithoutResult {
                    entityManager.find(Group::class.java, groupId).markAsEnded(clock.instant())
                    entityManager.remove(entityManager.find(Verification::class.java, deletedVerificationId))
                    entityManager.remove(entityManager.find(Promise::class.java, deletedPromiseId))
                    entityManager.remove(entityManager.find(Group::class.java, deletedGroupId))
                }

                getVerification(verificationId, owner.id).status shouldBe 200
                for (hiddenVerificationId in listOf(deletedVerificationId, deletedPromiseVerificationId, deletedGroupVerificationId)) {
                    val response = getVerification(hiddenVerificationId, owner.id)
                    response.status shouldBe 404
                    code(response) shouldBe "VERIFICATION_NOT_FOUND"
                }
            }

            test("로그인하지 않았거나 토큰의 회원이 없으면 401로 응답한다") {
                val owner = user("owner")
                val verificationId = verification(createRecordQueryPromise(group(owner), owner.id))

                getVerification(verificationId, null).status shouldBe 401
                getVerification(verificationId, "missing-user").status shouldBe 401
            }
        }

        context("인증 사진 조회") {
            test("내역과 나의 기록, 상세가 사진 인증의 사진을 담고 사진만 올린 인증의 내용은 null이다") {
                val owner = user("owner")
                val friend = user("friend")
                val promiseId = promise(group(owner, friend), owner.id)
                val textVerificationId = verification(promiseId, clock.instant().minusSeconds(2))
                val bothVerificationId = verification(promiseId, clock.instant().minusSeconds(1))
                val photoVerificationId = verification(promiseId, clock.instant(), null)
                val bothPhotoId = attachedPhoto(owner.id, bothVerificationId)
                val photoId = attachedPhoto(owner.id, photoVerificationId)

                val records = data(getPage(verificationPath(promiseId), friend.id)).path("records")
                records.values().map { it.path("verificationId").asString() } shouldBe listOf(photoVerificationId, bothVerificationId, textVerificationId)
                records[0].path("content").isNull shouldBe true
                assertPhoto(records[0].path("photo"), photoId)
                records[1].path("content").asString() shouldBe content
                assertPhoto(records[1].path("photo"), bothPhotoId)
                records[2].path("content").asString() shouldBe content
                records[2].path("photo").isNull shouldBe true

                val myRecords = data(getPage(myVerificationsPath, owner.id)).path("promises")[0].path("records")
                myRecords[0].path("content").isNull shouldBe true
                assertPhoto(myRecords[0].path("photo"), photoId)
                assertPhoto(myRecords[1].path("photo"), bothPhotoId)
                myRecords[2].path("photo").isNull shouldBe true

                val detail = data(getVerification(photoVerificationId, friend.id))
                detail.path("content").isNull shouldBe true
                assertPhoto(detail.path("photo"), photoId)
            }

            test("다른 대상에 연결한 사진과 정리 대상이 된 사진은 인증 사진으로 내려주지 않는다") {
                val owner = user("owner")
                val promiseId = promise(group(owner), owner.id)
                val verificationId = verification(promiseId)
                val discardedPhotoId = attachedPhoto(owner.id, verificationId)
                transaction.executeWithoutResult {
                    entityManager.find(StoredPhoto::class.java, discardedPhotoId).discard()
                    val profilePhoto = StoredPhoto.create(owner.id, PhotoContentType.JPEG, 1_000, clock.instant())
                    profilePhoto.markUploaded()
                    profilePhoto.attachTo(PhotoTargetType.PROFILE, verificationId)
                    entityManager.persist(profilePhoto)
                }

                data(getVerification(verificationId, owner.id)).path("photo").isNull shouldBe true
                data(getPage(verificationPath(promiseId), owner.id)).path("records")[0].path("photo").isNull shouldBe true
            }
        }

        context("인증 기록 조회 요청 검증") {
            test("size가 1부터 100 사이가 아니거나 커서가 ID 길이(13자)가 아니면 400으로 응답한다") {
                val owner = user("owner")
                val promiseId = createRecordQueryPromise(group(owner), owner.id)
                verification(promiseId)
                val invalidCursors = listOf("", "invalid", "0KZ8Q3V7R2M4", "0KZ8Q3V7R2M4TX", "2026-12-12T03:00:00Z")

                for (path in listOf(verificationPath(promiseId), myVerificationsPath)) {
                    for (size in listOf("0", "101", "-1", "abc")) {
                        val response = getPage(path, owner.id, size = size)
                        response.status shouldBe 400
                        code(response) shouldBe "INVALID_INPUT"
                    }
                    for (cursor in invalidCursors) {
                        val response = getPage(path, owner.id, cursor)
                        response.status shouldBe 400
                        code(response) shouldBe "INVALID_INPUT"
                    }
                }
            }

            test("커서는 인증 ID이고 그 ID보다 오래된 인증부터 읽으며 실제 인증의 ID가 아니어도 오류가 나지 않는다") {
                val owner = user("owner")
                val promiseId = createRecordQueryPromise(group(owner), owner.id)
                val ids = (1..3).map { verification(promiseId) }

                recordIds(data(getPage(verificationPath(promiseId), owner.id, ids[2]))) shouldBe listOf(ids[1], ids[0])

                // 어떤 인증의 ID도 아닌 13자도 비교 기준으로만 쓰인다. 가장 작은 값이면 빈 목록, 가장 큰 값이면 전체다.
                recordIds(data(getPage(verificationPath(promiseId), owner.id, "0000000000000"))).isEmpty() shouldBe true
                recordIds(data(getPage(verificationPath(promiseId), owner.id, "ZZZZZZZZZZZZZ"))) shouldBe ids.reversed()
                promiseIds(data(getPage(myVerificationsPath, owner.id, "0000000000000"))).isEmpty() shouldBe true
                promiseIds(data(getPage(myVerificationsPath, owner.id, "ZZZZZZZZZZZZZ"))) shouldBe listOf(promiseId)
            }

            test("로그인하지 않았거나 토큰의 회원이 없으면 401로 응답한다") {
                val owner = user("owner")
                val promiseId = createRecordQueryPromise(group(owner), owner.id)

                for (path in listOf(verificationPath(promiseId), myVerificationsPath)) {
                    getPage(path, null).status shouldBe 401
                    getPage(path, "missing-user").status shouldBe 401
                }
            }
        }
    }

    private fun withQueryCount(
        expected: Long,
        request: () -> MockHttpServletResponse,
    ): MockHttpServletResponse {
        val statistics = entityManagerFactory.unwrap(SessionFactory::class.java).statistics
        statistics.isStatisticsEnabled = true
        statistics.clear()

        try {
            val response = request()
            statistics.prepareStatementCount shouldBe expected

            return response
        } finally {
            statistics.isStatisticsEnabled = false
        }
    }

    private fun getVerification(
        verificationId: String,
        userId: String?,
    ): MockHttpServletResponse {
        return getPage("/api/v1/verifications/$verificationId", userId)
    }

    // 앱이 받은 커서를 요청 파라미터로 그대로 돌려보낸다.
    private fun getPage(
        path: String,
        userId: String?,
        cursor: String? = null,
        size: String? = null,
        recordSize: String? = null,
    ): MockHttpServletResponse {
        val builder = get(path)
        if (userId != null) {
            builder.with(jwt().jwt { it.subject(userId) })
        }
        if (cursor != null) {
            builder.param("cursor", cursor)
        }
        if (size != null) {
            builder.param("size", size)
        }

        recordSize?.let { builder.param("recordSize", it) }

        return mockMvc.perform(builder).andReturn().response
    }

    private fun registerForRecordQuery(
        userId: String,
        promiseId: String,
    ) {
        val request = post(verificationPath(promiseId)).with(jwt().jwt { it.subject(userId) })
            .contentType(MediaType.APPLICATION_JSON).content(jsonMapper.writeValueAsBytes(createVerificationRequestFixture(content)))
        mockMvc.perform(request).andReturn().response.status shouldBe 201
    }

    private fun verifiedDates(
        recordsHolder: JsonNode,
    ): List<String> {
        return recordsHolder.path("records").values().map { it.path("verificationDate").asString() }
    }

    private fun recordIds(
        recordsHolder: JsonNode,
    ): List<String> {
        return recordsHolder.path("records").values().map { it.path("verificationId").asString() }
    }

    private fun promiseIds(
        page: JsonNode,
    ): List<String> {
        return page.path("promises").values().map { it.path("promiseId").asString() }
    }

    private fun createRecordQueryPromise(
        groupId: String,
        userId: String,
        title: String = "책 읽기",
        startsOn: LocalDate = today,
        endsOn: LocalDate = startsOn.plusDays(27),
    ): String {
        return transaction.execute {
            val promise = promiseFixture(membership(groupId, userId).id, title, startsOn, endsOn)
            entityManager.persist(promise)
            promise.id
        }
    }

    private var extraSenderSequence = 0

    // 업로드를 마친 사진을 인증에 연결한 상태로 직접 저장한다.
    private fun attachedPhoto(
        uploaderUserId: String,
        verificationId: String,
    ): String {
        return transaction.execute {
            val storedPhoto = StoredPhoto.create(uploaderUserId, PhotoContentType.JPEG, 1_000, clock.instant())
            storedPhoto.markUploaded()
            storedPhoto.attachTo(PhotoTargetType.VERIFICATION, verificationId)
            entityManager.persist(storedPhoto)
            storedPhoto.id
        }
    }

    // 사진 응답이 사진 ID와 서명한 조회 주소를 담았는지 확인한다.
    private fun assertPhoto(
        photo: JsonNode,
        photoId: String,
    ) {
        photo.properties().map { it.key }.toSet() shouldBe setOf("photoId", "url")
        photo.path("photoId").asString() shouldBe photoId
        photo.path("url").asString().isNotBlank() shouldBe true
    }

    private fun cheer(
        senderUserId: String,
        verificationId: String,
        cheerType: CheerType,
    ): String {
        return transaction.execute {
            val verification = entityManager.find(Verification::class.java, verificationId)
            // 인증마다 한 사람은 한 번만 보낼 수 있다. 같은 사람을 다시 지정하면 집계용 다른 회원의 응원으로 저장한다.
            val alreadySent = entityManager.createQuery("select count(c) from Cheer c where c.senderUserId = :sender and c.verificationId = :verificationId", Long::class.javaObjectType)
                .setParameter("sender", senderUserId)
                .setParameter("verificationId", verificationId)
                .singleResult > 0
            val sender = if (alreadySent) "extra-${++extraSenderSequence}" else senderUserId
            val cheer = verificationCheerFixture(sender, verification, cheerType, clock.instant())
            entityManager.persist(cheer)
            cheer.id
        }
    }

    private fun membership(
        groupId: String,
        userId: String,
    ): GroupMember {
        return entityManager.createQuery("from GroupMember where groupId = :groupId and userId = :userId", GroupMember::class.java)
            .setParameter("groupId", groupId).setParameter("userId", userId).singleResult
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
        return call(HttpMethod.POST, verificationPath(promiseId), userId, createVerificationRequestFixture(content, photoId))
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
            val user = userFixture(SocialProvider.GOOGLE, nickname, nickname)
            timeZone?.let(user::updateTimeZone)
            entityManager.persist(user)
            user
        }
    }

    private fun group(
        vararg users: User,
    ): String {
        return transaction.execute {
            val group = groupFixture("VR%06d".format(++groupSequence))
            entityManager.persist(group)
            users.forEach { entityManager.persist(groupMemberFixture(group.id, it.id)) }
            group.id
        }
    }

    private fun promise(
        groupId: String,
        userId: String,
        startsOn: LocalDate = today,
        endsOn: LocalDate = startsOn.plusDays(6),
        verificationMethods: Set<VerificationMethod> = setOf(VerificationMethod.TEXT),
    ): String {
        return transaction.execute {
            val membership = entityManager.createQuery("from GroupMember where groupId = :groupId and userId = :userId", GroupMember::class.java)
                .setParameter("groupId", groupId).setParameter("userId", userId).singleResult
            val promise = promiseFixture(membership.id, "책 읽기", startsOn, endsOn, verificationMethods = verificationMethods)
            entityManager.persist(promise)
            promise.id
        }
    }

    private fun verification(
        promiseId: String,
        recordedAt: Instant = clock.instant(),
        content: String? = this.content,
    ): String {
        return transaction.execute {
            val verification = verificationFixture(promiseId, recordedAt, content)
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
