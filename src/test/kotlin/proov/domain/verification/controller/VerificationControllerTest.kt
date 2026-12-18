package proov.domain.verification.controller

import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import jakarta.persistence.LockModeType
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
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
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.verification.dto.request.CreateVerificationRequest
import proov.domain.verification.entity.Verification
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.JsonNode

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
    private val streakTimeZone = ZoneId.of("Asia/Seoul")
    private val streakPath = "/api/v1/users/me/verification-streak"
    private var streakFixtureSequence = 0

    init {
        beforeEach {
            clock.reset(Instant.parse("2026-12-12T03:00:00Z"))
        }

        context("인증 등록 API") {
            test("인증 ID와 공약, 요청 시각, 작성자 시간대 날짜를 반환하고 앞뒤 공백을 뺀 내용을 저장한다") {
                clock.reset(Instant.parse("2026-12-12T03:00:00.123456789Z"))
                val owner = user("owner")
                val promiseId = promise(group(owner), owner.id, today)

                val response = register(owner.id, promiseId, "  $content\n")
                response.status shouldBe 201
                val created = data(response)
                created.properties().map { it.key }.toSet() shouldBe setOf("verificationId", "promiseId", "recordedAt", "verificationDate")
                created.path("promiseId").asString() shouldBe promiseId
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
        return call(HttpMethod.POST, verificationPath(promiseId), userId, CreateVerificationRequest(content))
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
    ): String {
        return transaction.execute {
            val recordedAt = Instant.now()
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
