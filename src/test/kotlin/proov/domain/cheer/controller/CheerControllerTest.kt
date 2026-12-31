package proov.domain.cheer.controller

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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.transaction.support.TransactionTemplate
import proov.common.IntegrationSpec
import proov.config.AdjustableClock
import proov.config.AdjustableClockConfig
import proov.domain.cheer.entity.Cheer
import proov.domain.cheer.enums.CheerType
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.promise.entity.Promise
import proov.domain.user.enums.SocialProvider
import proov.domain.verification.entity.Verification
import proov.fixtures.CheerTargetFixture
import proov.fixtures.groupFixture
import proov.fixtures.groupMemberFixture
import proov.fixtures.ownerGroupMemberFixture
import proov.fixtures.promiseCheerFixture
import proov.fixtures.promiseFixture
import proov.fixtures.sendCheerRequestFixture
import proov.fixtures.userFixture
import proov.fixtures.verificationCheerFixture
import proov.fixtures.verificationFixture
import proov.global.common.time.TimeZones
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.JsonNode
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@ApplyExtension(SpringExtension::class)
@Import(AdjustableClockConfig::class)
class CheerControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val transaction: TransactionTemplate,
    @Autowired private val entityManager: EntityManager,
    @Autowired private val entityManagerFactory: EntityManagerFactory,
    @Autowired private val database: JdbcTemplate,
    @Autowired private val clock: AdjustableClock,
) : IntegrationSpec() {
    private var fixtureSequence = 0
    private var cheerDateSequence = 0L

    init {
        beforeEach {
            fixtureSequence = 0
            clock.reset(Instant.parse("2026-12-12T03:00:00Z"))
        }

        context("응원 보내기 API") {
            test("외부 회원은 모임 잠금을 기다리거나 응원 집계를 읽기 전에 거절한다") {
                val target = createTarget()
                val outsiderUserId = createAccount()
                val executor = Executors.newSingleThreadExecutor()

                try {
                    transaction.executeWithoutResult {
                        entityManager.find(Group::class.java, target.groupId, LockModeType.PESSIMISTIC_WRITE)
                        val rejectedRequest = executor.submit(Callable {
                            call(HttpMethod.POST, cheerPath(target.promiseId), outsiderUserId, sendCheerRequestFixture())
                        })

                        // 모임 행을 다른 트랜잭션이 잠근 동안에도 권한 없는 요청은 즉시 끝나야 한다.
                        errorCode(rejectedRequest.get(3, TimeUnit.SECONDS)) shouldBe "PROMISE_NOT_FOUND"
                        val rejectedVerificationRequest = executor.submit(Callable {
                            call(HttpMethod.POST, verificationCheerPath(target.verificationId), outsiderUserId, sendCheerRequestFixture())
                        })
                        errorCode(rejectedVerificationRequest.get(3, TimeUnit.SECONDS)) shouldBe "VERIFICATION_NOT_FOUND"
                    }
                    storedCheerCount() shouldBe 0L
                } finally {
                    executor.shutdownNow()
                }
            }

            test("네 가지 카드 중 선택한 하나를 공약에 저장하고 응원 ID를 반환한다") {
                for (cheerType in CheerType.entries) {
                    val target = createTarget()
                    val response = sendCheer(target, cheerType)
                    response.status shouldBe 201
                    val sentCheer = data(response)
                    val cheerId = sentCheer.path("cheerId").asString()
                    sentCheer.path("promiseId").asString() shouldBe target.promiseId
                    sentCheer.path("verificationId").isNull shouldBe true
                    sentCheer.path("cheerType").asString() shouldBe cheerType.name
                    sentCheer.path("sentAt").asString() shouldBe clock.instant().toString()

                    transaction.executeWithoutResult {
                        val cheer = entityManager.find(Cheer::class.java, cheerId)
                        cheer.senderUserId shouldBe target.senderUserId
                        cheer.promiseId shouldBe target.promiseId
                        cheer.verificationId shouldBe null
                        cheer.type shouldBe cheerType
                        cheer.sentAt shouldBe clock.instant()
                    }
                }
            }

            test("인증 응원은 인증의 공약에 저장하고 공약 직접 응원과 인증별 제한은 구분한다") {
                val target = createTarget()
                val anotherVerificationId = createVerification(target.promiseId)
                sendCheer(target).status shouldBe 201
                val response = sendCheer(target, verificationId = target.verificationId)
                response.status shouldBe 201
                sendCheer(target, verificationId = anotherVerificationId).status shouldBe 201

                transaction.executeWithoutResult {
                    val cheer = entityManager.find(Cheer::class.java, data(response).path("cheerId").asString())
                    cheer.verificationId shouldBe target.verificationId
                    cheer.promiseId shouldBe target.promiseId
                }
                val duplicate = sendCheer(target, CheerType.GREAT_JOB, target.verificationId)
                duplicate.status shouldBe 409
                errorCode(duplicate) shouldBe "CHEER_ALREADY_SENT"

                // 공약과 달리 인증은 날짜가 바뀌어도 다시 보낼 수 없다.
                clock.advance(Duration.ofDays(1))
                errorCode(sendCheer(target, verificationId = target.verificationId)) shouldBe "CHEER_ALREADY_SENT"
                sendCheer(target).status shouldBe 201
            }

            test("카드를 바꿔도 같은 날 같은 대상에는 한 번만 보내고 다음 현지 날짜에는 다시 보낸다") {
                clock.reset(Instant.parse("2026-12-12T14:59:59Z"))
                val target = createTarget()
                sendCheer(target).status shouldBe 201
                val duplicate = sendCheer(target, CheerType.CONGRATULATIONS)
                duplicate.status shouldBe 409
                errorCode(duplicate) shouldBe "CHEER_ALREADY_SENT_TODAY"
                clock.advance(Duration.ofSeconds(1))
                sendCheer(target, CheerType.CONGRATULATIONS).status shouldBe 201
                storedCheerCount() shouldBe 2L
            }

            test("보낸 회원의 시간대를 사용하며 일광 절약 시간의 23시간짜리 하루도 자정으로 구분한다") {
                clock.reset(Instant.parse("2026-03-08T05:00:00Z"))
                val target = createTarget(ZoneId.of("America/New_York"))
                sendCheer(target).status shouldBe 201
                clock.advance(Duration.ofHours(22).plusMinutes(59).plusSeconds(59))
                errorCode(sendCheer(target)) shouldBe "CHEER_ALREADY_SENT_TODAY"
                clock.advance(Duration.ofSeconds(1))
                sendCheer(target).status shouldBe 201
            }

            test("다른 회원과 다른 공약은 각각 독립적으로 하루 한 번 보낼 수 있다") {
                val target = createTarget()
                val anotherSenderId = createAccount()
                transaction.executeWithoutResult {
                    entityManager.persist(groupMemberFixture(target.groupId, anotherSenderId))
                }
                val anotherPromiseId = createPromise(target.ownerGroupMemberId)

                sendCheer(target).status shouldBe 201
                call(HttpMethod.POST, cheerPath(target.promiseId), anotherSenderId, sendCheerRequestFixture()).status shouldBe 201
                call(HttpMethod.POST, cheerPath(anotherPromiseId), target.senderUserId, sendCheerRequestFixture()).status shouldBe 201
                storedCheerCount() shouldBe 3L
            }

            test("로그인 누락, 존재하지 않는 회원과 잘못된 카드는 저장하지 않는다") {
                val target = createTarget()
                call(HttpMethod.POST, cheerPath(target.promiseId), null, sendCheerRequestFixture()).status shouldBe 401
                call(HttpMethod.POST, cheerPath(target.promiseId), "0000000000000", sendCheerRequestFixture()).status shouldBe 401
                for (body in listOf(mapOf("cheerType" to "UNKNOWN"), emptyMap<String, String>(), mapOf("cheerType" to listOf("CHEER_UP", "GREAT_JOB")))) {
                    call(HttpMethod.POST, cheerPath(target.promiseId), target.senderUserId, body).status shouldBe 400
                }
                storedCheerCount() shouldBe 0L
            }

            test("자기 공약과 인증, 외부 회원, 없는 대상을 구분한다") {
                val target = createTarget()
                val outsiderUserId = createAccount()
                val body = sendCheerRequestFixture()

                for (path in listOf(cheerPath(target.promiseId), verificationCheerPath(target.verificationId))) {
                    val selfResponse = call(HttpMethod.POST, path, target.ownerUserId, body)
                    selfResponse.status shouldBe 403
                    errorCode(selfResponse) shouldBe "CHEER_TO_SELF_NOT_ALLOWED"
                }
                errorCode(call(HttpMethod.POST, cheerPath(target.promiseId), outsiderUserId, body)) shouldBe "PROMISE_NOT_FOUND"
                errorCode(call(HttpMethod.POST, verificationCheerPath(target.verificationId), outsiderUserId, body)) shouldBe "VERIFICATION_NOT_FOUND"
                call(HttpMethod.POST, cheerPath("x"), target.senderUserId, body).status shouldBe 404
                errorCode(sendCheer(target, verificationId = "x")) shouldBe "VERIFICATION_NOT_FOUND"
                call(HttpMethod.POST, verificationCheerPath(target.verificationId), null, body).status shouldBe 401
                storedCheerCount() shouldBe 0L
            }

            test("삭제된 인증, 삭제된 공약과 모임, 나간 참여에는 응원을 저장하지 않는다") {
                val target = createTarget()
                transaction.executeWithoutResult { entityManager.remove(entityManager.find(Verification::class.java, target.verificationId)) }
                errorCode(sendCheer(target, verificationId = target.verificationId)) shouldBe "VERIFICATION_NOT_FOUND"
                transaction.executeWithoutResult { entityManager.remove(entityManager.find(GroupMember::class.java, target.senderGroupMemberId)) }
                errorCode(sendCheer(target)) shouldBe "PROMISE_NOT_FOUND"
                errorCode(sendCheer(target, verificationId = target.verificationId)) shouldBe "VERIFICATION_NOT_FOUND"

                val deletedPromiseTarget = createTarget()
                transaction.executeWithoutResult { entityManager.remove(entityManager.find(Promise::class.java, deletedPromiseTarget.promiseId)) }
                errorCode(sendCheer(deletedPromiseTarget)) shouldBe "PROMISE_NOT_FOUND"
                errorCode(sendCheer(deletedPromiseTarget, verificationId = deletedPromiseTarget.verificationId)) shouldBe "VERIFICATION_NOT_FOUND"

                val deletedGroupTarget = createTarget()
                transaction.executeWithoutResult { entityManager.remove(entityManager.find(Group::class.java, deletedGroupTarget.groupId)) }
                errorCode(sendCheer(deletedGroupTarget)) shouldBe "PROMISE_NOT_FOUND"
                storedCheerCount() shouldBe 0L
            }

            test("종료된 모임은 새 응원을 막고 기존 받은 응원 조회는 허용한다") {
                val target = createTarget()
                sendCheer(target).status shouldBe 201
                transaction.executeWithoutResult { entityManager.find(Group::class.java, target.groupId).markAsEnded(clock.instant()) }

                val response = sendCheer(target)
                response.status shouldBe 409
                errorCode(response) shouldBe "GROUP_ENDED"
                errorCode(sendCheer(target, verificationId = target.verificationId)) shouldBe "GROUP_ENDED"
                data(call(HttpMethod.GET, cheerPath(target.promiseId), target.ownerUserId)).path("receivedCheerCount").asLong() shouldBe 1L
            }

            test("동시 전송 두 건도 하나만 저장하고 나머지는 오늘 이미 보낸 응원으로 응답한다") {
                val target = createTarget()
                val completed = sendConcurrently { sendCheer(target) }

                completed.map { it.status }.sorted() shouldBe listOf(201, 409)
                errorCode(completed.single { it.status == 409 }) shouldBe "CHEER_ALREADY_SENT_TODAY"
                storedCheerCount() shouldBe 1L
            }

            test("응원끼리는 같은 모임의 공유 잠금을 기다리지 않는다") {
                val target = createTarget()
                val executor = Executors.newSingleThreadExecutor()
                try {
                    transaction.executeWithoutResult {
                        entityManager.find(Group::class.java, target.groupId, LockModeType.PESSIMISTIC_READ)
                        val response = executor.submit(Callable { sendCheer(target) })

                        response.get(3, TimeUnit.SECONDS).status shouldBe 201
                    }
                } finally {
                    executor.shutdownNow()
                }
            }

            test("동시에 보낸 인증 응원도 하나만 저장한다") {
                val target = createTarget()
                val completed = sendConcurrently { sendCheer(target, verificationId = target.verificationId) }

                completed.map { it.status }.sorted() shouldBe listOf(201, 409)
                errorCode(completed.single { it.status == 409 }) shouldBe "CHEER_ALREADY_SENT"
                storedCheerCount() shouldBe 1L
            }

            test("모임을 변경하는 동안 기다리고 자정 대기 전 요청 날짜로 기록한다") {
                clock.reset(Instant.parse("2026-12-12T14:59:59.999999Z"))
                val target = createTarget()
                val executor = Executors.newSingleThreadExecutor()
                try {
                    val waitingRequest = transaction.execute {
                        database.execute("set local lock_timeout = '3s'")
                        entityManager.find(Group::class.java, target.groupId, LockModeType.PESSIMISTIC_WRITE)
                        val response = executor.submit(Callable { sendCheer(target) })
                        awaitGroupLockWaiter()

                        clock.advance(Duration.ofSeconds(1))
                        response
                    }
                    waitingRequest.get(10, TimeUnit.SECONDS).status shouldBe 201
                    database.queryForObject("select sent_at from cheers", Instant::class.java) shouldBe Instant.parse("2026-12-12T14:59:59.999999Z")
                    sendCheer(target).status shouldBe 201
                } finally {
                    executor.shutdownNow()
                }
            }
        }

        context("받은 응원 조회 API") {
            test("응원 수와 관계없이 회원 확인과 접근 권한을 포함한 응원 집계 두 번만 조회한다") {
                val target = createTarget()
                repeat(12) { createCheer(target, CheerType.CHEER_UP) }
                val statistics = entityManagerFactory.unwrap(SessionFactory::class.java).statistics
                statistics.isStatisticsEnabled = true

                try {
                    for ((path, viewerUserId) in listOf(
                        cheerPath(target.promiseId) to target.ownerUserId,
                    )) {
                        statistics.clear()
                        call(HttpMethod.GET, path, viewerUserId).status shouldBe 200
                        statistics.prepareStatementCount shouldBe 2L
                    }
                } finally {
                    statistics.isStatisticsEnabled = false
                }
            }

            test("공약과 인증 응원을 합쳐 전체 개수와 유형별 개수를 반환하고 마지막 수신 시각 순으로 정렬한다") {
                val target = createTarget()
                createCheer(target, CheerType.CHEER_UP, sentAt = clock.instant().minusSeconds(30))
                createCheer(target, CheerType.GREAT_JOB, sentAt = clock.instant().minusSeconds(20))
                createCheer(target, CheerType.CHEER_UP, target.verificationId)
                val response = call(HttpMethod.GET, cheerPath(target.promiseId), target.senderUserId)
                response.status shouldBe 200
                data(response).properties().map { it.key }.toSet() shouldBe setOf("receivedCheerCount", "cheers")
                data(response).path("receivedCheerCount").asLong() shouldBe 3L
                val receivedCheers = data(response).path("cheers").values().toList()
                receivedCheers.map { it.path("cheerType").asString() } shouldBe listOf("CHEER_UP", "GREAT_JOB")
                receivedCheers.map { it.path("receivedCount").asLong() } shouldBe listOf(2L, 1L)
                receivedCheers.first().path("lastReceivedAt").asString() shouldBe clock.instant().toString()
                data(call(HttpMethod.GET, cheerPath(target.promiseId), target.ownerUserId)) shouldBe data(response)
            }

            test("한 번 이상 받은 네 종류만 노출하고 수신 시각 동률은 카드 순서로 정렬한다") {
                val target = createTarget()
                for (cheerType in CheerType.entries.reversed()) {
                    createCheer(target, cheerType)
                }
                val receivedCheers = data(call(HttpMethod.GET, cheerPath(target.promiseId), target.ownerUserId))
                receivedCheers.path("receivedCheerCount").asLong() shouldBe 4L
                receivedCheers.path("cheers").values().map { it.path("cheerType").asString() }.toList() shouldBe CheerType.entries.map { it.name }
            }

            test("받은 응원이 없거나 받은 응원이 모두 삭제되면 전체 개수 0과 빈 목록을 반환한다") {
                val target = createTarget()
                val emptyCheers = data(call(HttpMethod.GET, cheerPath(target.promiseId), target.senderUserId))
                emptyCheers.path("receivedCheerCount").asLong() shouldBe 0L
                emptyCheers.path("cheers").isEmpty shouldBe true

                val directCheerId = createCheer(target, CheerType.GREAT_JOB)
                transaction.executeWithoutResult {
                    entityManager.remove(entityManager.find(Cheer::class.java, directCheerId))
                }
                val response = call(HttpMethod.GET, cheerPath(target.promiseId), target.senderUserId)
                response.status shouldBe 200
                data(response) shouldBe emptyCheers
            }

            test("공약별 목록은 현재 모임원에게만 공개하고 삭제된 공약은 숨긴다") {
                val target = createTarget()
                val path = cheerPath(target.promiseId)
                call(HttpMethod.GET, path, null).status shouldBe 401
                call(HttpMethod.GET, path, "0000000000000").status shouldBe 401
                call(HttpMethod.GET, path, createAccount()).status shouldBe 404
                call(HttpMethod.GET, cheerPath("x"), target.senderUserId).status shouldBe 404
                transaction.executeWithoutResult { entityManager.remove(entityManager.find(GroupMember::class.java, target.senderGroupMemberId)) }
                call(HttpMethod.GET, path, target.senderUserId).status shouldBe 404
                transaction.executeWithoutResult { entityManager.remove(entityManager.find(Promise::class.java, target.promiseId)) }
                call(HttpMethod.GET, path, target.ownerUserId).status shouldBe 404
            }

        }
    }

    private fun createTarget(
        senderTimeZone: ZoneId? = null,
    ): CheerTargetFixture {
        val ownerUserId = createAccount()
        val senderUserId = createAccount(senderTimeZone)

        return transaction.execute {
            val group = groupFixture("CH%06d".format(++fixtureSequence))
            entityManager.persist(group)
            val ownerGroupMember = ownerGroupMemberFixture(group.id, ownerUserId)
            val senderGroupMember = groupMemberFixture(group.id, senderUserId)
            entityManager.persist(ownerGroupMember)
            entityManager.persist(senderGroupMember)
            val promiseId = createPromise(ownerGroupMember.id)
            val verificationId = createVerification(promiseId)

            CheerTargetFixture(ownerUserId, senderUserId, group.id, ownerGroupMember.id, senderGroupMember.id, promiseId, verificationId)
        }
    }

    private fun createAccount(
        timeZone: ZoneId? = null,
    ): String {
        return transaction.execute {
            val sequence = ++fixtureSequence
            val user = userFixture(SocialProvider.KAKAO, "cheer-user-$sequence", "회원$sequence")
            timeZone?.let(user::updateTimeZone)
            entityManager.persist(user)

            user.id
        }
    }

    private fun createPromise(
        groupMemberId: String,
    ): String {
        return transaction.execute {
            val promise = promiseFixture(groupMemberId)
            entityManager.persist(promise)

            promise.id
        }
    }

    private fun createVerification(
        promiseId: String,
    ): String {
        return transaction.execute {
            val verification = verificationFixture(promiseId, clock.instant())
            entityManager.persist(verification)

            verification.id
        }
    }

    // 같은 보낸 회원의 공약 응원을 여러 건 만들 때 하루 한 번 제약에 걸리지 않도록 매번 다른 날짜를 쓴다.
    private fun nextCheerDate(): LocalDate {
        cheerDateSequence += 1

        return LocalDate.EPOCH.plusDays(cheerDateSequence)
    }

    private fun createCheer(
        target: CheerTargetFixture,
        cheerType: CheerType,
        verificationId: String? = null,
        promiseId: String = target.promiseId,
        sentAt: Instant = clock.instant(),
    ): String {
        return transaction.execute {
            val cheer = if (verificationId == null) {
                promiseCheerFixture(target.senderUserId, promiseId, cheerType, sentAt, nextCheerDate())
            } else {
                verificationCheerFixture(target.senderUserId, entityManager.find(Verification::class.java, verificationId), cheerType, sentAt)
            }
            entityManager.persist(cheer)

            cheer.id
        }
    }

    private fun sendCheer(
        target: CheerTargetFixture,
        cheerType: CheerType = CheerType.CHEER_UP,
        verificationId: String? = null,
    ): MockHttpServletResponse {
        val path = verificationId?.let(::verificationCheerPath) ?: cheerPath(target.promiseId)

        return call(HttpMethod.POST, path, target.senderUserId, sendCheerRequestFixture(cheerType))
    }

    // 두 요청이 동시에 저장을 시도하도록 같은 신호를 기다렸다가 보낸다.
    private fun sendConcurrently(
        send: () -> MockHttpServletResponse,
    ): List<MockHttpServletResponse> {
        val executor = Executors.newFixedThreadPool(2)
        val start = CountDownLatch(1)
        try {
            val responses = (1..2).map {
                executor.submit(Callable {
                    start.await(5, TimeUnit.SECONDS)
                    send()
                })
            }
            start.countDown()

            return responses.map { it.get(10, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
    }

    private fun verificationCheerPath(
        verificationId: String,
    ): String {
        return "/api/v1/verifications/$verificationId/cheers"
    }

    private fun cheerPath(
        promiseId: String,
    ): String {
        return "/api/v1/promises/$promiseId/cheers"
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

    private fun errorCode(
        response: MockHttpServletResponse,
    ): String {
        return jsonMapper.readTree(response.contentAsByteArray).path("code").asString()
    }

    private fun storedCheerCount(): Long {
        return database.queryForObject("select count(*) from cheers", Long::class.java)!!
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
        error("응원 요청이 모임 행의 잠금을 기다리지 않았습니다.")
    }
}
