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
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.transaction.support.TransactionTemplate
import proov.common.IntegrationSpec
import proov.config.AdjustableClock
import proov.config.AdjustableClockConfig
import proov.domain.group.entity.Group
import proov.domain.cheer.entity.Cheer
import proov.domain.cheer.enums.CheerType
import proov.domain.group.entity.GroupMember
import proov.domain.promise.entity.Promise
import proov.domain.promise.enums.VerificationMethod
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
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import proov.fixtures.createVerificationRequestFixture
import proov.fixtures.groupFixture
import proov.fixtures.groupMemberFixture
import proov.fixtures.promiseCheerFixture
import proov.fixtures.promiseFixture
import proov.fixtures.userFixture
import proov.fixtures.verificationCheerFixture
import proov.fixtures.verificationFixture
import java.time.ZoneOffset

@ApplyExtension(SpringExtension::class)
@Import(AdjustableClockConfig::class)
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
    private val streakTimeZone = ZoneId.of("Asia/Seoul")
    private val streakPath = "/api/v1/users/me/verification-streak"
    private var streakFixtureSequence = 0

    init {
        beforeEach {
            groupSequence = 0
            clock.reset(Instant.parse("2026-12-12T03:00:00Z"))
        }

        context("인증 등록 API") {
            test("공약 기간 밖 등록은 INSERT 전에 거절한다") {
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
                    "verificationId", "promiseId", "recordedAtUtc", "authorLocalDate",
                )
                created.path("promiseId").asString() shouldBe promiseId
                created.path("recordedAtUtc").asString() shouldBe "2026-12-12T03:00:00.123456Z"
                created.path("authorLocalDate").asString() shouldBe "2026-12-12"

                transaction.executeWithoutResult {
                    val verification = entityManager.find(Verification::class.java, created.path("verificationId").asString())
                    verification.promiseId shouldBe promiseId
                    verification.content shouldBe content
                    verification.recordedAtUtc shouldBe Instant.parse("2026-12-12T03:00:00.123456Z")
                    verification.authorLocalDate shouldBe today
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

                data(register(seoulMember.id, seoulPromiseId)).path("authorLocalDate").asString() shouldBe "2026-12-12"
                clock.advance(Duration.ofSeconds(1))
                code(register(seoulMember.id, seoulPromiseId)) shouldBe "VERIFICATION_OUTSIDE_PROMISE_PERIOD"

                // 서울이 13일이 된 같은 시각에도 로스앤젤레스는 12일 아침이라 종료일 당일로 인증된다.
                data(register(westernMember.id, westernPromiseId)).path("authorLocalDate").asString() shouldBe "2026-12-12"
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
                data(register(owner.id, promiseId)).path("authorLocalDate").asString() shouldBe "2026-12-12"
                clock.advance(Duration.ofSeconds(1))
                data(register(owner.id, promiseId)).path("authorLocalDate").asString() shouldBe "2026-12-13"

                // 시간대를 옮긴 뒤의 인증만 새 시간대의 날짜로 저장한다. 로스앤젤레스는 같은 시각이 12일 오후다.
                transaction.executeWithoutResult { entityManager.find(User::class.java, owner.id).updateTimeZone(ZoneId.of("America/Los_Angeles")) }
                data(register(owner.id, promiseId)).path("authorLocalDate").asString() shouldBe "2026-12-12"
                database.queryForList("select author_local_date from verifications order by recorded_at_utc, id", LocalDate::class.java) shouldBe listOf(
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
                    data(response).path("authorLocalDate").asString() shouldBe "2026-12-12"
                    database.queryForObject("select recorded_at_utc from verifications", Instant::class.java) shouldBe Instant.parse("2026-12-12T14:59:59.999999Z")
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
                record.properties().map { it.key }.toSet() shouldBe setOf("verificationId", "content", "recordedAtUtc", "authorLocalDate", "cheers")
                record.path("content").asString() shouldBe content
                record.path("recordedAtUtc").asString() shouldBe "2026-12-12T03:00:00Z"
                record.path("authorLocalDate").asString() shouldBe "2026-12-12"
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
                authorLocalDates(data(getPage(verificationPath(promiseId), seoulFriend.id))) shouldBe listOf("2026-12-13", "2026-12-12")

                transaction.executeWithoutResult { entityManager.find(User::class.java, romeOwner.id).updateTimeZone(ZoneId.of("Asia/Seoul")) }
                authorLocalDates(data(getPage(verificationPath(promiseId), seoulFriend.id))) shouldBe listOf("2026-12-13", "2026-12-12")
                val myRecords = data(getPage(myVerificationsPath, romeOwner.id)).path("promises")[0]
                authorLocalDates(myRecords) shouldBe listOf("2026-12-13", "2026-12-12")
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
                    "promiseId", "promiseTitle", "groupId", "groupName", "verificationCount", "latestRecordedAtUtc", "records", "nextRecordsCursor",
                )
                activeGroup.path("promiseTitle").asString() shouldBe "책 읽기"
                activeGroup.path("groupId").asString() shouldBe groupId
                activeGroup.path("groupName").asString() shouldBe "책 읽는 모임"
                activeGroup.path("verificationCount").asLong() shouldBe 5L
                activeGroup.path("latestRecordedAtUtc").asString() shouldBe "2026-12-12T03:00:00Z"
                recordIds(activeGroup) shouldBe activeVerificationIds.take(3)
                activeGroup.path("nextRecordsCursor").isNull shouldBe false

                val latestRecord = activeGroup.path("records")[0]
                latestRecord.properties().map { it.key }.toSet() shouldBe setOf("verificationId", "content", "recordedAtUtc", "authorLocalDate", "cheers")
                latestRecord.path("authorLocalDate").asString() shouldBe "2026-12-12"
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

                // 회원 확인 1회와 접근 권한 확인 1회 외에 인증과 응원 조회는 1회다.
                val promisePage = withQueryCount(3) { getPage(verificationPath(promiseIds.first()), owner.id, size = "2") }
                promisePage.status shouldBe 200
                val records = data(promisePage).path("records")
                records.size() shouldBe 2
                records.values().forEach { it.path("cheers").size() shouldBe 4 }

                // 회원 확인 1회 외에 공약 요약 1회와 모든 공약의 인증 및 응원 1회다. 공약 수에 따라 증가하지 않는다.
                val myPage = withQueryCount(3) { getPage(myVerificationsPath, owner.id, recordSize = "2") }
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
                promiseVerifications.path("latestRecordedAtUtc").asString() shouldBe "2026-12-12T02:59:59Z"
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
                    "content", "recordedAtUtc", "authorLocalDate", "cheers", "cheered",
                )
                detail.path("verificationId").asString() shouldBe verificationId
                detail.path("promiseId").asString() shouldBe promiseId
                detail.path("promiseTitle").asString() shouldBe "아침 달리기"
                detail.path("groupId").asString() shouldBe groupId
                detail.path("groupName").asString() shouldBe "책 읽는 모임"
                detail.path("ownerNickname").asString() shouldBe "owner"
                detail.path("isMine").asBoolean() shouldBe true
                detail.path("content").asString() shouldBe content
                detail.path("recordedAtUtc").asString() shouldBe "2026-12-12T03:00:00Z"
                detail.path("authorLocalDate").asString() shouldBe "2026-12-12"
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
                detail.path("authorLocalDate").asString() shouldBe "2026-12-12"
                transaction.executeWithoutResult { entityManager.find(User::class.java, owner.id).updateTimeZone(ZoneId.of("Asia/Seoul")) }
                data(getVerification(verificationId, friend.id)).path("authorLocalDate").asString() shouldBe "2026-12-12"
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

        context("GET /api/v1/users/me/verification-streak") {
            beforeEach {
                streakFixtureSequence = 0
                clock.reset(Instant.parse("2026-12-10T03:00:00Z"))
            }

            test("인증이 없으면 현재 연속 일수와 최고 기록 두 값만 0으로 반환한다") {
                val user = createStreakUser()
                createStreakPromise(createStreakGroup(user), user.id)

                val streak = getStreak(user.id)

                streak.properties().map { it.key }.toSet() shouldBe setOf("currentStreakDays", "longestStreakDays")
                streak.path("currentStreakDays").asInt() shouldBe 0
                streak.path("longestStreakDays").asInt() shouldBe 0
            }

            test("같은 날 여러 번 인증해도 하루로 센다") {
                val user = createStreakUser()
                val promiseId = createStreakPromise(createStreakGroup(user), user.id)
                recordStreakDates(promiseId, streakTimeZone, "2026-12-10", "2026-12-10", "2026-12-10")

                getStreakDays(user.id) shouldBe listOf(1, 1)
            }

            test("오늘까지 하루도 빠지지 않고 이어진 일수를 센다") {
                val user = createStreakUser()
                val promiseId = createStreakPromise(createStreakGroup(user), user.id)
                recordStreakDates(promiseId, streakTimeZone, "2026-12-08", "2026-12-09", "2026-12-10")

                getStreakDays(user.id) shouldBe listOf(3, 3)
            }

            test("오늘 아직 인증하지 않았어도 어제까지 이어진 일수를 유지하고 오늘 인증하면 하루가 늘어난다") {
                val user = createStreakUser()
                val promiseId = createStreakPromise(createStreakGroup(user), user.id)
                recordStreakDates(promiseId, streakTimeZone, "2026-12-08", "2026-12-09")

                getStreakDays(user.id) shouldBe listOf(2, 2)
                recordStreakDates(promiseId, streakTimeZone, "2026-12-10")
                getStreakDays(user.id) shouldBe listOf(3, 3)
            }

            test("어제와 오늘 모두 인증이 없으면 현재 연속 일수는 0이고 최고 기록은 남는다") {
                val user = createStreakUser()
                val promiseId = createStreakPromise(createStreakGroup(user), user.id)
                recordStreakDates(promiseId, streakTimeZone, "2026-12-07", "2026-12-08")

                getStreakDays(user.id) shouldBe listOf(0, 2)
            }

            test("현재 연속 일수보다 긴 과거 기록을 최고 기록으로 반환한다") {
                val user = createStreakUser()
                val promiseId = createStreakPromise(createStreakGroup(user), user.id)
                recordStreakDates(promiseId, streakTimeZone, "2026-12-01", "2026-12-02", "2026-12-03", "2026-12-04")
                recordStreakDates(promiseId, streakTimeZone, "2026-12-09", "2026-12-10")

                getStreakDays(user.id) shouldBe listOf(2, 4)
            }

            test("회원 시간대의 자정을 기준으로 인증 날짜를 나눈다") {
                val user = createStreakUser()
                val promiseId = createStreakPromise(createStreakGroup(user), user.id)
                // 한국 시간으로 12월 9일 23:59:59와 12월 10일 00:00:00이다. UTC로는 같은 12월 9일이다.
                createStreakVerification(promiseId, Instant.parse("2026-12-09T14:59:59Z"))
                createStreakVerification(promiseId, Instant.parse("2026-12-09T15:00:00Z"))

                getStreakDays(user.id) shouldBe listOf(2, 2)
            }

            test("하루 인증이 없으면 회원 시간대의 다음 날 자정에 현재 연속 일수가 0이 된다") {
                val user = createStreakUser()
                val promiseId = createStreakPromise(createStreakGroup(user), user.id)
                recordStreakDates(promiseId, streakTimeZone, "2026-12-08", "2026-12-09")

                // 한국 시간으로 12월 10일 23:59:59까지는 어제까지의 기록이 이어진다.
                clock.reset(Instant.parse("2026-12-10T14:59:59Z"))
                getStreakDays(user.id) shouldBe listOf(2, 2)
                clock.reset(Instant.parse("2026-12-10T15:00:00Z"))
                getStreakDays(user.id) shouldBe listOf(0, 2)
            }

            test("같은 인증 시각도 회원마다 저장된 시간대의 날짜로 세고 일광 절약 시간으로 23시간인 하루도 자정으로 나눈다") {
                val newYorkUser = createStreakUser(ZoneId.of("America/New_York"))
                val seoulUser = createStreakUser(streakTimeZone)
                val groupId = createStreakGroup(newYorkUser, seoulUser)
                // 뉴욕은 2026-03-08에 일광 절약 시간을 시작한다. 3월 8일 자정은 05:00Z, 3월 9일 자정은 04:00Z다.
                val verifiedAts = listOf("2026-03-08T04:59:59Z", "2026-03-08T05:00:00Z", "2026-03-09T03:59:59Z", "2026-03-09T04:00:00Z")
                for (user in listOf(newYorkUser, seoulUser)) {
                    val promiseId = createStreakPromise(groupId, user.id)
                    verifiedAts.forEach { createStreakVerification(promiseId, Instant.parse(it), requireNotNull(user.timeZone)) }
                }
                clock.reset(Instant.parse("2026-03-09T12:00:00Z"))

                // 뉴욕 날짜로는 3월 7일, 8일, 9일이고 한국 날짜로는 3월 8일과 9일이다.
                getStreakDays(newYorkUser.id) shouldBe listOf(3, 3)
                getStreakDays(seoulUser.id) shouldBe listOf(2, 2)
            }

            test("회원이 시간대를 바꿔도 저장된 인증 날짜와 최고 기록은 그대로이고 오늘만 새 시간대로 정한다") {
                val user = createStreakUser(streakTimeZone)
                val promiseId = createStreakPromise(createStreakGroup(user), user.id)
                // 한국 시간으로 12월 8일, 9일, 10일 00:30에 인증했다. 로스앤젤레스 시간으로 다시 계산하면 하루씩 앞당겨지는 시각이다.
                for (verifiedAt in listOf("2026-12-07T15:30:00Z", "2026-12-08T15:30:00Z", "2026-12-09T15:30:00Z")) {
                    createStreakVerification(promiseId, Instant.parse(verifiedAt))
                }
                getStreakDays(user.id) shouldBe listOf(3, 3)

                transaction.executeWithoutResult {
                    entityManager.find(User::class.java, user.id).updateTimeZone(ZoneId.of("America/Los_Angeles"))
                }

                // 서버 시각은 같지만 로스앤젤레스의 오늘은 12월 9일이다. 저장된 12월 8일과 9일이 현재 기록이고 최고 기록은 3일 그대로다.
                getStreakDays(user.id) shouldBe listOf(2, 3)
            }

            test("여러 모임과 여러 공약의 내 인증을 합쳐서 세고 다른 회원의 인증은 넣지 않는다") {
                val user = createStreakUser()
                val friend = createStreakUser()
                val firstGroupId = createStreakGroup(user, friend)
                val secondGroupId = createStreakGroup(user)
                recordStreakDates(createStreakPromise(firstGroupId, user.id), streakTimeZone, "2026-12-08")
                recordStreakDates(createStreakPromise(firstGroupId, user.id), streakTimeZone, "2026-12-09")
                recordStreakDates(createStreakPromise(secondGroupId, user.id), streakTimeZone, "2026-12-10")
                recordStreakDates(createStreakPromise(firstGroupId, friend.id), streakTimeZone, "2026-12-07")

                getStreakDays(user.id) shouldBe listOf(3, 3)
                getStreakDays(friend.id) shouldBe listOf(0, 1)
            }

            test("삭제된 모임과 참여, 공약, 인증의 기록은 세지 않는다") {
                val user = createStreakUser()
                val keptGroupId = createStreakGroup(user)
                val leftGroupId = createStreakGroup(user)
                val deletedGroupId = createStreakGroup(user)
                val keptPromiseId = createStreakPromise(keptGroupId, user.id)
                val deletedPromiseId = createStreakPromise(keptGroupId, user.id)
                recordStreakDates(keptPromiseId, streakTimeZone, "2026-12-10")
                val deletedVerificationId = recordStreakDates(keptPromiseId, streakTimeZone, "2026-12-09").single()
                recordStreakDates(deletedPromiseId, streakTimeZone, "2026-12-08")
                recordStreakDates(createStreakPromise(leftGroupId, user.id), streakTimeZone, "2026-12-07")
                recordStreakDates(createStreakPromise(deletedGroupId, user.id), streakTimeZone, "2026-12-06")
                getStreakDays(user.id) shouldBe listOf(5, 5)

                transaction.executeWithoutResult { entityManager.remove(entityManager.find(Group::class.java, deletedGroupId)) }
                getStreakDays(user.id) shouldBe listOf(4, 4)
                transaction.executeWithoutResult { entityManager.remove(getStreakMembership(leftGroupId, user.id)) }
                getStreakDays(user.id) shouldBe listOf(3, 3)
                transaction.executeWithoutResult { entityManager.remove(entityManager.find(Promise::class.java, deletedPromiseId)) }
                getStreakDays(user.id) shouldBe listOf(2, 2)
                transaction.executeWithoutResult {
                    entityManager.remove(entityManager.find(Verification::class.java, deletedVerificationId))
                }
                getStreakDays(user.id) shouldBe listOf(1, 1)
            }

            test("종료된 모임의 인증도 현재 참여 중이면 계속 센다") {
                val user = createStreakUser()
                val groupId = createStreakGroup(user)
                recordStreakDates(createStreakPromise(groupId, user.id), streakTimeZone, "2026-12-09", "2026-12-10")
                transaction.executeWithoutResult { entityManager.find(Group::class.java, groupId).markAsEnded(clock.instant()) }

                getStreakDays(user.id) shouldBe listOf(2, 2)
            }

            test("로그인하지 않았거나 토큰의 회원이 없으면 401로 응답한다") {
                mockMvc.perform(get(streakPath)).andReturn().response.status shouldBe 401
                mockMvc.perform(get(streakPath).with(jwt().jwt { it.subject("missing-user") })).andReturn().response.status shouldBe 401
            }
        }
    }

    private fun getStreak(
        userId: String,
    ): JsonNode {
        val response = mockMvc.perform(get(streakPath).with(jwt().jwt { it.subject(userId) })).andReturn().response
        response.status shouldBe 200

        return jsonMapper.readTree(response.contentAsByteArray).path("data")
    }

    // 현재 연속 일수와 최고 기록을 순서대로 반환한다.
    private fun getStreakDays(
        userId: String,
    ): List<Int> {
        val streak = getStreak(userId)

        return listOf(streak.path("currentStreakDays").asInt(), streak.path("longestStreakDays").asInt())
    }

    private fun createStreakUser(
        timeZone: ZoneId? = null,
    ): User {
        return transaction.execute {
            val sequence = ++streakFixtureSequence
            val user = User.create(SocialProvider.GOOGLE, "streak-user-$sequence", "회원$sequence")
            if (timeZone != null) {
                user.updateTimeZone(timeZone)
            }
            entityManager.persist(user)
            user
        }
    }

    private fun createStreakGroup(
        vararg users: User,
    ): String {
        return transaction.execute {
            val group = Group.create("책 읽는 모임", "ST%06d".format(++streakFixtureSequence), 10)
            entityManager.persist(group)
            users.forEach { entityManager.persist(GroupMember.create(group.id, it.id)) }
            group.id
        }
    }

    private fun getStreakMembership(
        groupId: String,
        userId: String,
    ): GroupMember {
        return entityManager.createQuery("from GroupMember where groupId = :groupId and userId = :userId", GroupMember::class.java)
            .setParameter("groupId", groupId)
            .setParameter("userId", userId)
            .singleResult
    }

    private fun createStreakPromise(
        groupId: String,
        userId: String,
    ): String {
        return transaction.execute {
            val startsOn = LocalDate.of(2026, 1, 1)
            val promise = Promise.create(getStreakMembership(groupId, userId).id, "책 읽기", 7, 1, startsOn, startsOn.plusDays(27), startsOn)
            entityManager.persist(promise)
            promise.id
        }
    }

    // 지정한 시간대의 날짜마다 정오에 인증을 하나씩 저장한다.
    private fun recordStreakDates(
        promiseId: String,
        timeZone: ZoneId,
        vararg dates: String,
    ): List<String> {
        return dates.map { createStreakVerification(promiseId, LocalDate.parse(it).atTime(12, 0).atZone(timeZone).toInstant(), timeZone) }
    }

    // 인증한 날짜는 인증 서비스처럼 인증 시각을 그때의 회원 시간대로 바꾼 값으로 저장한다.
    private fun createStreakVerification(
        promiseId: String,
        verifiedAt: Instant,
        timeZone: ZoneId = streakTimeZone,
    ): String {
        return transaction.execute {
            val verifiedOn = verifiedAt.atZone(timeZone).toLocalDate()
            val verification = Verification.create(promiseId, "오늘도 책을 읽고 인증 기록을 남겼어요", verifiedAt, verifiedOn)
            entityManager.persist(verification)
            verification.id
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

    private fun authorLocalDates(
        recordsHolder: JsonNode,
    ): List<String> {
        return recordsHolder.path("records").values().map { it.path("authorLocalDate").asString() }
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
        content: String = this.content,
    ): MockHttpServletResponse {
        return call(HttpMethod.POST, verificationPath(promiseId), userId, createVerificationRequestFixture(content))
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
        recordedAtUtc: Instant = clock.instant(),
    ): String {
        return transaction.execute {
            val verification = verificationFixture(promiseId, recordedAtUtc, content)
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
