package proov.domain.verification.controller

import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.transaction.support.TransactionTemplate
import proov.common.IntegrationSpec
import proov.config.VerificationClockConfig
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import proov.domain.cheer.entity.Cheer
import proov.domain.cheer.enums.CheerType
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.promise.entity.Promise
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.verification.entity.Verification
import proov.domain.verification.service.VerificationService
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

@ApplyExtension(SpringExtension::class)
@Import(VerificationClockConfig::class)
class VerificationControllerTest(
    @Autowired private val mvc: MockMvc,
    @Autowired private val json: JsonMapper,
    @Autowired private val tx: TransactionTemplate,
    @Autowired private val em: EntityManager,
    @Autowired private val clock: Clock,
    @Autowired private val service: VerificationService,
) : IntegrationSpec() {
    private val text = "오늘도 약속대로 삼십 분 동안 걸었습니다."
    private val myHistory = "/api/v1/users/me/verifications"
    private val seoul = ZoneId.of("Asia/Seoul")

    init {
        test("공약별 기록은 최신 인증순으로 묶고 묶음과 내부 기록을 각각 이어 읽는다") {
            val owner = account("history-owner")
            val friend = account("history-friend")
            val group = group("ABC12345", owner, friend)
            val first = promise(group, owner, "첫 공약")
            val second = promise(group, owner, "둘째 공약")
            promise(group, owner, "빈 공약")
            val foreign = promise(group, friend, "친구 공약")
            val now = clock.instant()
            val firstIds = tx.execute {
                (1L..5L).map { offset ->
                    val row = Verification.create(first, text, now.minusSeconds(offset))
                    em.persist(row)
                    if (offset == 1L) {
                        em.persist(Cheer.createForVerification(friend, row, CheerType.CONGRATULATIONS))
                        em.persist(Cheer.createForVerification(friend, row, CheerType.CONGRATULATIONS))
                        em.persist(Cheer.createForPromise(friend, first, CheerType.KEEP_GOING))
                    }
                    row.id
                }
            }
            tx.executeWithoutResult {
                em.persist(Verification.create(second, text, now.minusSeconds(3)))
                em.persist(Verification.create(foreign, text, now))
            }

            val path = "$myHistory/by-promise"
            val firstPage = data(call(HttpMethod.GET, "$path?size=1", owner))
            val firstGroup = firstPage.path("groups").single()
            firstGroup.path("promiseId").asString() shouldBe first
            firstGroup.path("verificationCount").asInt() shouldBe 5
            firstGroup.path("records").values().map { it.path("verificationId").asString() } shouldBe firstIds.take(3)
            val cheers = firstGroup.path("records")[0].path("cheers").single()
            cheers.path("type").asString() shouldBe "CONGRATULATIONS"
            cheers.path("count").asInt() shouldBe 2
            val cursor = firstGroup.path("nextRecordsCursor").asString()
            ids(data(call(HttpMethod.GET, "${url(first)}?cursor=$cursor", owner))) shouldBe firstIds.drop(3)

            val nextGroup = firstPage.path("nextCursor").asString()
            val lastPage = data(call(HttpMethod.GET, "$path?size=1&cursor=$nextGroup", owner))
            lastPage.path("groups").single().path("promiseId").asString() shouldBe second
            lastPage.hasNonNull("nextCursor") shouldBe false
            lastPage.path("groups").single().hasNonNull("nextRecordsCursor") shouldBe false
            call(HttpMethod.GET, "$path?cursor=invalid", owner).status shouldBe 400
            call(HttpMethod.GET, path, null).status shouldBe 401
        }
        test("회원 현지 날짜가 공약의 마지막 날이면 인증하고 첫 온보딩을 완료한다") {
            val now = clock.instant()
            val utcDay = now.atZone(ZoneOffset.UTC).toLocalDate()
            val zone = ZoneId.of("America/Los_Angeles")
            val localDay = now.atZone(zone).toLocalDate()
            (localDay != utcDay) shouldBe true

            val owner = account("owner", zone)
            val group = group("ABC12345", owner)
            val promise = promise(group, owner, "걷기", localDay.minusDays(2), localDay)
            val response = call(HttpMethod.POST, url(promise), owner, "  $text  ")
            response.status shouldBe 201
            val created = data(response)
            created.path("verifiedOn").asString() shouldBe localDay.toString()
            created.path("verifiedAt").asString().let(Instant::parse) shouldBe now.truncatedTo(ChronoUnit.MICROS)
            completed(owner) shouldBe true

            val records = data(call(HttpMethod.GET, url(promise), owner)).path("records")
            records.size() shouldBe 1
            records[0].path("content").asString() shouldBe text
            records[0].path("verifiedOn").asString() shouldBe localDay.toString()
            records[0].path("verificationId").asString() shouldBe created.path("verificationId").asString()
        }

        test("소유권과 활성 참여 및 기간을 검증하고 등록 실패 시 온보딩을 완료하지 않는다") {
            val owner = account("owner")
            val friend = account("friend")
            val stranger = account("stranger")
            val group = group("ABC12345", owner, friend)
            val day = LocalDate.now(clock.withZone(seoul))
            val active = promise(group, owner, "공약", day, day.plusDays(2))
            val future = promise(group, owner, "내일", day.plusDays(1), day.plusDays(3))
            val past = promise(group, owner, "지난 공약", day.minusDays(3), day.minusDays(1))
            call(HttpMethod.POST, url(active), null, text).status shouldBe 401
            call(HttpMethod.POST, url(active), friend, text).status shouldBe 403
            call(HttpMethod.GET, url(active), stranger).status shouldBe 404
            for (outside in listOf(future, past)) {
                val response = call(HttpMethod.POST, url(outside), owner, text)
                response.status shouldBe 409
                json.readTree(response.contentAsByteArray).path("code").asString() shouldBe "VERIFICATION_OUTSIDE_PROMISE_PERIOD"
            }
            tx.executeWithoutResult { em.find(Group::class.java, group).markAsEnded(clock.instant()) }
            call(HttpMethod.POST, url(active), owner, text).status shouldBe 403
            completed(owner) shouldBe false
            completed(friend) shouldBe false
            count() shouldBe 0L
        }

        test("공백을 제외한 유니코드 코드 포인트 15자에서 300자까지 저장하며 같은 날 여러 번 인증할 수 있다") {
            val owner = account("owner")
            val group = group("ABC12345", owner)
            val promise = promise(group, owner)
            val symbol = "🙂"
            for (invalid in listOf(" ".repeat(40), "  ${symbol.repeat(14)}  ", symbol.repeat(301))) {
                call(HttpMethod.POST, url(promise), owner, invalid).status shouldBe 400
            }
            completed(owner) shouldBe false
            for (length in listOf(15, 300)) {
                call(HttpMethod.POST, url(promise), owner, symbol.repeat(length)).status shouldBe 201
            }
            count() shouldBe 2L
        }

        test("인증과 온보딩을 반영한 트랜잭션이 롤백되면 어느 변경도 남지 않는다") {
            val owner = account("owner")
            val group = group("ABC12345", owner)
            val promise = promise(group, owner)
            tx.executeWithoutResult { status ->
                service.createVerification(owner, promise, text)
                em.flush()
                em.clear()
                completed(owner) shouldBe true
                count() shouldBe 1L
                status.setRollbackOnly()
            }
            completed(owner) shouldBe false
            count() shouldBe 0L
        }

        test("같은 시각에 작성한 인증과 페이지 사이의 새 기록이 있어도 커서가 겹치거나 누락되지 않는다") {
            val owner = account("owner")
            val viewer = account("viewer")
            val group = group("ABC12345", owner, viewer)
            val promise = promise(group, owner)
            val expectedIds = (1..3).map {
                data(call(HttpMethod.POST, url(promise), owner, text)).path("verificationId").asString()
            }.sortedDescending()
            val first = data(call(HttpMethod.GET, "${url(promise)}?size=2", viewer))
            ids(first) shouldBe expectedIds.take(2)
            val cursor = first.path("nextCursor").asString()
            data(call(HttpMethod.POST, url(promise), owner, text))
            val next = data(call(HttpMethod.GET, "${url(promise)}?size=2&cursor=$cursor", viewer))
            ids(next) shouldBe expectedIds.drop(2)
            next.hasNonNull("nextCursor") shouldBe false

            for (query in listOf("size=0", "size=101", "cursor=invalid", "cursor=9999_bad")) {
                call(HttpMethod.GET, "${url(promise)}?$query", viewer).status shouldBe 400
                call(HttpMethod.GET, "$myHistory?$query", viewer).status shouldBe 400
            }
        }

        test("내 기록은 여러 모임의 내 공약만 연결하고 삭제된 공약과 탈퇴한 참여의 기록은 숨긴다") {
            val owner = account("owner")
            val friend = account("friend")
            val groupA = group("ABC12345", owner, friend)
            val groupB = group("ABD12345", owner)
            val first = promise(groupA, owner, "걷기")
            val second = promise(groupB, owner, "달리기")
            val others = promise(groupA, friend, "독서")
            listOf(first to owner, second to owner, others to friend).forEach { (id, author) ->
                call(HttpMethod.POST, url(id), author, text).status shouldBe 201
            }

            val mine = data(call(HttpMethod.GET, "$myHistory?size=1", owner))
            val last = data(call(HttpMethod.GET, "$myHistory?size=1&cursor=${mine.path("nextCursor").asString()}", owner))
            val all = listOf(mine, last).map { it.path("records")[0] }
            all.map { it.path("promiseId").asString() }.toSet() shouldBe setOf(first, second)
            all.map { it.path("promiseTitle").asString() }.toSet() shouldBe setOf("걷기", "달리기")
            all.map { it.path("groupId").asString() }.toSet() shouldBe setOf(groupA, groupB)
            data(call(HttpMethod.GET, myHistory, friend)).path("records").size() shouldBe 1

            tx.executeWithoutResult {
                em.remove(em.find(Promise::class.java, second))
                em.remove(membership(groupA, owner))
            }
            data(call(HttpMethod.GET, myHistory, owner)).path("records").size() shouldBe 0
            call(HttpMethod.GET, url(others), owner).status shouldBe 404
            call(HttpMethod.POST, url(first), owner, text).status shouldBe 403
            completed(owner) shouldBe true
        }
    }

    private fun url(
        promise: String,
    ): String {
        return "/api/v1/promises/$promise/verifications"
    }

    private fun call(
        method: HttpMethod,
        path: String,
        account: String?,
        content: String? = null,
    ): MockHttpServletResponse {
        val builder = request(method, path)
        if (account != null) {
            builder.with(jwt().jwt { it.subject(account) })
        }
        if (content != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(mapOf("content" to content)))
        }

        return mvc.perform(builder).andReturn().response
    }

    private fun data(
        response: MockHttpServletResponse,
    ): JsonNode {
        return json.readTree(response.contentAsByteArray).path("data")
    }

    private fun ids(
        page: JsonNode,
    ): List<String> {
        return page.path("records").values().map { it.path("verificationId").asString() }
    }

    private fun completed(
        account: String,
    ): Boolean {
        return tx.execute { em.find(User::class.java, account).onboardingCompleted }
    }

    private fun count(): Long {
        return tx.execute { em.createQuery("select count(v) from Verification v", Long::class.javaObjectType).singleResult }
    }

    private fun account(
        name: String,
        zone: ZoneId? = null,
    ): String {
        return tx.execute {
            val user = User.create(SocialProvider.GOOGLE, name, name, name)
            if (zone != null) user.updateTimeZone(zone)
            em.persist(user)
            user.id
        }
    }

    private fun group(
        code: String,
        vararg accounts: String,
    ): String {
        return tx.execute {
            val group = Group.create("모임", code, 10)
            em.persist(group)
            accounts.forEach { em.persist(GroupMember.create(group.id, it)) }
            group.id
        }
    }

    private fun membership(
        groupId: String,
        owner: String,
    ): GroupMember {
        return em.createQuery(
            "from GroupMember where groupId = :groupId and userId = :ownerId",
            GroupMember::class.java,
        ).setParameter("groupId", groupId).setParameter("ownerId", owner).singleResult
    }

    private fun promise(
        groupId: String,
        owner: String,
        title: String = "공약",
        start: LocalDate = LocalDate.now(clock.withZone(seoul)),
        end: LocalDate = start.plusDays(2),
    ): String {
        return tx.execute {
            val promise = Promise.create(membership(groupId, owner).id, title, 7, 1, start, end, start)
            em.persist(promise)
            promise.id
        }
    }
}
