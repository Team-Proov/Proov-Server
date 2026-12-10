package proov.domain.cheer.controller

import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import org.hibernate.SessionFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.transaction.support.TransactionTemplate
import proov.common.IntegrationSpec
import proov.domain.cheer.entity.Cheer
import proov.domain.cheer.enums.CheerType
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.promise.entity.Promise
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.verification.entity.Verification
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate

@ApplyExtension(SpringExtension::class)
@TestPropertySource(properties = ["spring.jpa.properties.hibernate.generate_statistics=true", "spring.jpa.properties.hibernate.session.events.log=false"])
class CheerControllerTest(
    @Autowired private val mvc: MockMvc,
    @Autowired private val mapper: JsonMapper,
    @Autowired private val transactions: TransactionTemplate,
    @Autowired private val entities: EntityManager,
    @Autowired private val database: JdbcTemplate,
) : IntegrationSpec() {
    private val receivedPath = "/api/v1/users/me/cheers"

    init {
        test("보내기와 받은함 모두 로그인이 필요하고 요청 값이 잘못되면 응원을 기록하지 않는다") {
            val target = createTarget()
            val sendPath = "/api/v1/promises/${target.promiseId}/cheers"
            call(HttpMethod.POST, sendPath, null, mapOf("type" to "CHEER_UP")).status shouldBe 401
            call(HttpMethod.GET, receivedPath, null).status shouldBe 401
            call(HttpMethod.POST, sendPath, target.friendId, mapOf("type" to "UNKNOWN")).status shouldBe 400
            call(HttpMethod.POST, sendPath, target.friendId, mapOf("type" to "CHEER_UP", "verificationId" to "x")).status shouldBe 400
            call(HttpMethod.GET, "$receivedPath?promiseId=x", target.ownerId).status shouldBe 400

            received(target.ownerId).isEmpty() shouldBe true
        }

        test("다른 모임, 자기 공약, 다른 공약의 인증과 이미 나간 모임에는 응원을 보낼 수 없다") {
            val target = createTarget()
            val outsider = account("외부")
            val otherPromise = createPromise(target.ownerMembershipId)
            val otherVerification = createVerification(otherPromise)
            send(target.ownerId, target.promiseId).status shouldBe 403
            send(outsider, target.promiseId).status shouldBe 404
            send(target.friendId, target.promiseId, verificationId = otherVerification).status shouldBe 404
            call(HttpMethod.GET, "$receivedPath?promiseId=${target.promiseId}", target.friendId).status shouldBe 404
            transactions.executeWithoutResult {
                entities.remove(entities.find(GroupMember::class.java, target.friendMembershipId))
            }
            send(target.friendId, target.promiseId).status shouldBe 404
        }

        test("공약에 직접 보낸 내 최근 응원만 복원하고 다른 회원과 인증에 보낸 응원은 제외한다") {
            val target = createTarget()
            val path = "/api/v1/promises/${target.promiseId}/cheers/me"
            val otherId = account("다른친구")
            call(HttpMethod.GET, path, null).status shouldBe 401
            call(HttpMethod.GET, path, otherId).status shouldBe 404
            transactions.executeWithoutResult { entities.persist(GroupMember.create(target.groupId, otherId)) }
            send(otherId, target.promiseId, CheerType.GREAT_JOB).status shouldBe 201
            send(target.friendId, target.promiseId, CheerType.CHEER_UP, target.verificationId).status shouldBe 201

            fun readStatus(): JsonNode {
                val response = call(HttpMethod.GET, path, target.friendId)
                response.status shouldBe 200
                return mapper.readTree(response.contentAsByteArray).path("data")
            }

            val statistics = entities.entityManagerFactory.unwrap(SessionFactory::class.java).statistics
            val queriesBefore = statistics.prepareStatementCount
            val empty = readStatus()
            statistics.prepareStatementCount - queriesBefore shouldBe 1L
            empty.path("promiseId").asString() shouldBe target.promiseId
            empty.path("lastSentType").isNull shouldBe true
            empty.path("lastSentAt").isNull shouldBe true
            val earlier = createCheer(target, target.promiseId, CheerType.KEEP_GOING)
            val later = createCheer(target, target.promiseId, CheerType.CONGRATULATIONS)
            val sameTime = Instant.parse("2026-01-01T00:00:00Z")
            setCreatedAt(earlier, sameTime)
            setCreatedAt(later, sameTime)
            readStatus().path("lastSentType").asString() shouldBe "CONGRATULATIONS"
            readStatus().path("lastSentAt").asString() shouldBe sameTime.toString()
            transactions.executeWithoutResult { entities.remove(entities.find(Cheer::class.java, later)) }
            readStatus().path("lastSentType").asString() shouldBe "KEEP_GOING"

            transactions.executeWithoutResult { entities.remove(entities.find(GroupMember::class.java, target.friendMembershipId)) }
            call(HttpMethod.GET, path, target.friendId).status shouldBe 404
        }

        test("종료한 모임에 새 응원은 보낼 수 없고 기존 응원은 받은함에서 볼 수 있다") {
            val target = createTarget()
            send(target.friendId, target.promiseId).status shouldBe 201
            transactions.executeWithoutResult {
                entities.find(Group::class.java, target.groupId).markAsEnded(Instant.now())
            }

            send(target.friendId, target.promiseId).status shouldBe 404
            received(target.ownerId).first().path("count").asLong() shouldBe 1L
        }

        test("공약과 인증에 받은 응원을 종류별로 합산하고 최근 순과 동률 순서를 유지한다") {
            val target = createTarget()
            val otherPromise = createPromise(target.ownerMembershipId)
            val earliest = Instant.parse("2026-01-01T00:00:00Z")
            val latest = earliest.plusSeconds(60)
            val cheerUp = createCheer(target, target.promiseId, CheerType.CHEER_UP)
            val verifiedCheer = createCheer(target, target.promiseId, CheerType.CHEER_UP, target.verificationId)
            val great = createCheer(target, otherPromise, CheerType.GREAT_JOB)
            setCreatedAt(cheerUp, earliest)
            setCreatedAt(verifiedCheer, latest)
            setCreatedAt(great, latest)

            val all = received(target.ownerId)
            all.map { it.path("type").asString() } shouldBe listOf("GREAT_JOB", "CHEER_UP")
            all.map { it.path("count").asLong() } shouldBe listOf(1L, 2L)
            all.first().path("lastReceivedAt").asString() shouldBe latest.toString()
            val ownPromise = received(target.ownerId, target.promiseId)
            ownPromise.first().path("type").asString() shouldBe "CHEER_UP"
            ownPromise.first().path("count").asLong() shouldBe 2L
            received(target.friendId).isEmpty() shouldBe true
        }

        test("모임원은 공약과 인증의 받은 응원만 합산해 최근 순서로 보고 개인 응원함은 소유자만 본다") {
            val target = createTarget()
            val path = "/api/v1/promises/${target.promiseId}/cheers"
            val otherPromise = createPromise(target.ownerMembershipId)
            val outsider = account("외부친구")
            call(HttpMethod.GET, path, null).status shouldBe 401
            call(HttpMethod.GET, path, outsider).status shouldBe 404
            call(HttpMethod.GET, "/api/v1/promises/x/cheers", target.friendId).status shouldBe 400

            val empty = call(HttpMethod.GET, path, target.friendId)
            empty.status shouldBe 200
            mapper.readTree(empty.contentAsByteArray).path("data").isEmpty shouldBe true

            val first = Instant.parse("2026-01-02T00:00:00Z")
            val last = first.plusSeconds(20)
            setCreatedAt(createCheer(target, target.promiseId, CheerType.CHEER_UP), first)
            setCreatedAt(createCheer(target, target.promiseId, CheerType.GREAT_JOB), first.plusSeconds(10))
            setCreatedAt(createCheer(target, target.promiseId, CheerType.CHEER_UP, target.verificationId), last)
            createCheer(target, otherPromise, CheerType.GREAT_JOB)

            val friendResponse = call(HttpMethod.GET, path, target.friendId)
            friendResponse.status shouldBe 200
            val items = mapper.readTree(friendResponse.contentAsByteArray).path("data").toList()
            items.map { it.path("type").asString() } shouldBe listOf("CHEER_UP", "GREAT_JOB")
            items.map { it.path("count").asLong() } shouldBe listOf(2L, 1L)
            items.first().path("lastReceivedAt").asString() shouldBe last.toString()
            val ownerResponse = call(HttpMethod.GET, path, target.ownerId)
            ownerResponse.status shouldBe 200
            mapper.readTree(ownerResponse.contentAsByteArray).path("data").toList() shouldBe items
            call(HttpMethod.GET, "$receivedPath?promiseId=${target.promiseId}", target.friendId).status shouldBe 404
        }

        test("종료한 모임은 받은 응원을 조회할 수 있고 탈퇴한 멤버와 삭제한 공약은 조회할 수 없다") {
            val target = createTarget()
            val path = "/api/v1/promises/${target.promiseId}/cheers"
            createCheer(target, target.promiseId, CheerType.CHEER_UP)
            transactions.executeWithoutResult {
                entities.find(Group::class.java, target.groupId).markAsEnded(Instant.now())
            }
            call(HttpMethod.GET, path, target.friendId).status shouldBe 200
            transactions.executeWithoutResult {
                entities.remove(entities.find(GroupMember::class.java, target.friendMembershipId))
            }
            call(HttpMethod.GET, path, target.friendId).status shouldBe 404
            transactions.executeWithoutResult {
                entities.remove(entities.find(Promise::class.java, target.promiseId))
            }
            call(HttpMethod.GET, path, target.ownerId).status shouldBe 404
        }

        test("삭제한 인증, 응원, 공약과 탈퇴한 발신자는 받은 응원에 포함되지 않는다") {
            val target = createTarget()
            val plain = createCheer(target, target.promiseId, CheerType.CHEER_UP)
            createCheer(target, target.promiseId, CheerType.CHEER_UP, target.verificationId)
            transactions.executeWithoutResult {
                entities.remove(entities.find(Verification::class.java, target.verificationId))
            }
            received(target.ownerId).first().path("count").asLong() shouldBe 1L
            send(target.friendId, target.promiseId, verificationId = target.verificationId).status shouldBe 404
            transactions.executeWithoutResult {
                entities.remove(entities.find(Cheer::class.java, plain))
            }
            received(target.ownerId).isEmpty() shouldBe true

            createCheer(target, target.promiseId, CheerType.GREAT_JOB)
            transactions.executeWithoutResult {
                entities.remove(entities.find(User::class.java, target.friendId))
            }
            received(target.ownerId).isEmpty() shouldBe true
            transactions.executeWithoutResult {
                entities.remove(entities.find(Promise::class.java, target.promiseId))
            }
            call(HttpMethod.GET, "$receivedPath?promiseId=${target.promiseId}", target.ownerId).status shouldBe 404
        }
    }

    private fun send(
        senderId: String,
        promiseId: String,
        type: CheerType = CheerType.CHEER_UP,
        verificationId: String? = null,
    ): MockHttpServletResponse {
        val body = mapOf("type" to type.name, "verificationId" to verificationId)

        return call(HttpMethod.POST, "/api/v1/promises/$promiseId/cheers", senderId, body)
    }

    private fun received(
        userId: String,
        promiseId: String? = null,
    ): List<JsonNode> {
        val path = if (promiseId == null) receivedPath else "$receivedPath?promiseId=$promiseId"
        val response = call(HttpMethod.GET, path, userId)
        response.status shouldBe 200

        return mapper.readTree(response.contentAsByteArray).path("data").toList()
    }

    private fun createCheer(
        target: Target,
        promiseId: String,
        type: CheerType,
        verificationId: String? = null,
    ): String {
        val response = send(target.friendId, promiseId, type, verificationId)
        response.status shouldBe 201

        return mapper.readTree(response.contentAsByteArray).path("data").path("cheerId").asString()
    }

    private fun setCreatedAt(
        cheerId: String,
        time: Instant,
    ) {
        database.update("update cheers set created_at = ? where id = ?", Timestamp.from(time), cheerId)
    }

    private fun call(
        method: HttpMethod,
        path: String,
        userId: String?,
        body: Map<String, String?>? = null,
    ): MockHttpServletResponse {
        val builder = request(method, path)
        if (userId != null) {
            builder.with(jwt().jwt { it.subject(userId) })
        }
        if (body != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsBytes(body))
        }

        return mvc.perform(builder).andReturn().response
    }

    private fun createTarget(): Target {
        val ownerId = account("소유자")
        val friendId = account("친구")

        return transactions.execute {
            val group = Group.create("응원 모임", "ABC12345", 10)
            entities.persist(group)
            val ownerMember = GroupMember.create(group.id, ownerId)
            val friendMember = GroupMember.create(group.id, friendId)
            entities.persist(ownerMember)
            entities.persist(friendMember)
            val promiseId = createPromise(ownerMember.id)
            Target(ownerId, friendId, group.id, ownerMember.id, friendMember.id, promiseId, createVerification(promiseId))
        }
    }

    private fun account(
        name: String,
    ): String {
        return transactions.execute {
            val user = User.create(SocialProvider.GOOGLE, name, name, name)
            entities.persist(user)
            user.id
        }
    }

    private fun createPromise(
        membershipId: String,
    ): String {
        return transactions.execute {
            val start = LocalDate.of(2026, 1, 5)
            val promise = Promise.create(
                groupMemberId = membershipId,
                title = "산책",
                weeklyTargetDays = 7,
                dailyTargetCount = 1,
                startsOn = start,
                today = start,
            )
            entities.persist(promise)
            promise.id
        }
    }

    private fun createVerification(
        promiseId: String,
    ): String {
        return transactions.execute {
            val proof = Verification.create(promiseId, "친구와 오늘의 산책을 마치고 인증합니다.", Instant.now())
            entities.persist(proof)
            proof.id
        }
    }

    private data class Target(
        val ownerId: String,
        val friendId: String,
        val groupId: String,
        val ownerMembershipId: String,
        val friendMembershipId: String,
        val promiseId: String,
        val verificationId: String,
    )
}
