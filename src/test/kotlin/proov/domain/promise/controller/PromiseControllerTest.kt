package proov.domain.promise.controller

import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.transaction.support.TransactionTemplate
import proov.common.IntegrationSpec
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.promise.dto.request.SavePromiseRequest
import proov.domain.promise.enums.VerificationMethod
import proov.domain.promise.entity.Promise
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.verification.entity.Verification
import tools.jackson.databind.json.JsonMapper
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@ApplyExtension(SpringExtension::class)
class PromiseControllerTest(
    @Autowired private val mvc: MockMvc,
    @Autowired private val json: JsonMapper,
    @Autowired private val tx: TransactionTemplate,
    @Autowired private val em: EntityManager,
) : IntegrationSpec() {
    private val seoul = ZoneId.of("Asia/Seoul")
    private val today get() = LocalDate.now(seoul)
    private val base = "/api/v1/promises"

    init {
        test("인증 방식을 하나 이상 선택하고 수정에서 생략하면 기존 방식을 유지한다") {
            val owner = account("proof-method")
            val group = group("ABC12345", owner)
            val original = values(group)
            val empty = original.copy(verificationMethods = emptySet())
            call(HttpMethod.POST, base, owner.id, empty).status shouldBe 400

            val id = data(call(HttpMethod.POST, base, owner.id, original)).path("promiseId").asString()
            val path = "$base/$id"
            data(call(HttpMethod.GET, path, owner.id)).path("verificationMethods").values()
                .map { it.asString() } shouldBe listOf("TEXT")

            val photo = original.copy(verificationMethods = setOf(VerificationMethod.PHOTO))
            data(call(HttpMethod.PUT, path, owner.id, photo)).path("revisionCount").asInt() shouldBe 1
            data(call(HttpMethod.PUT, path, owner.id, original)).path("revisionCount").asInt() shouldBe 1
            data(call(HttpMethod.GET, path, owner.id)).path("verificationMethods").values()
                .map { it.asString() } shouldBe listOf("PHOTO")

            val both = original.copy(verificationMethods = VerificationMethod.entries.toSet())
            data(call(HttpMethod.PUT, path, owner.id, both)).path("revisionCount").asInt() shouldBe 2
            data(call(HttpMethod.GET, path, owner.id)).path("verificationMethods").values()
                .map { it.asString() }.toSet() shouldBe setOf("TEXT", "PHOTO")
        }

        test("참여자가 공약을 만들면 첫 주 보정과 기본 4주 기간을 상세 조회에서 확인할 수 있다") {
            val owner = account("one")
            val friend = account("two")
            val group = group("ABC12345", owner, friend)
            val friday = today.with(TemporalAdjusters.nextOrSame(DayOfWeek.FRIDAY))
            val response = call(
                HttpMethod.POST,
                base,
                owner.id,
                values(
                    group,
                    friday,
                    weekly = 4,
                ),
            )
            response.status shouldBe 201
            val promiseId = data(response).path("promiseId").asString()
            val monday = friday.plusDays(3)
            val detail = data(
                call(
                    HttpMethod.GET,
                    "$base/$promiseId",
                    friend.id,
                ),
            )
            detail.path("startsOn").asString() shouldBe monday.toString()
            detail.path("endsOn").asString() shouldBe monday.plusDays(27).toString()
            detail.path("targetVerificationCount").asLong() shouldBe 16L
            detail.path("mine").asBoolean() shouldBe false
            detail.path("currentStreakDays").asInt() shouldBe 0
        }

        test("회원 현지 날짜로 인증을 집계하고 첫 주와 마지막 주에 실제로 남은 날짜만 목표에 반영한다") {
            val owner = account(
                "stats",
                ZoneId.of("America/Los_Angeles"),
            )
            val group = group("ABC12345", owner)
            val localToday = LocalDate.now(ZoneId.of("America/Los_Angeles"))
            val saturday = localToday.with(TemporalAdjusters.previous(DayOfWeek.SATURDAY))
            val promise = tx.execute {
                val member = em.createQuery(
                    "from GroupMember where userId = :id",
                    GroupMember::class.java,
                )
                    .setParameter("id", owner.id).singleResult
                val promise = Promise.create(
                    member.id,
                    "산책",
                    2,
                    2,
                    saturday,
                    saturday.plusDays(9),
                    saturday,
                )
                em.persist(promise)
                val zone = ZoneId.of("America/Los_Angeles")
                listOf(1L, 1L, 2L, 4L).forEach { days ->
                    val verifiedAt = localToday.minusDays(days).atStartOfDay(zone).plusMinutes(1).toInstant()
                    em.persist(
                        Verification.create(promise.id, "오래 걷는 오늘의 실천 인증 기록입니다.", verifiedAt),
                    )
                }
                promise.id
            }
            val detail = data(
                call(
                    HttpMethod.GET,
                    "$base/$promise",
                    owner.id,
                ),
            )
            detail.path("verificationCount").asLong() shouldBe 4L
            detail.path("targetVerificationCount").asLong() shouldBe 10L
            detail.path("achievementRate").asInt() shouldBe 40
            detail.path("currentStreakDays").asInt() shouldBe 2
        }

        test("고정 오프셋 회원의 자정 직전과 직후 인증을 서로 다른 날짜로 집계한다") {
            val zones = listOf("+09:00" to "ABC12345", "UTC-05:30" to "ABD12345")
            for ((zoneId, code) in zones) {
                val zone = ZoneId.of(zoneId)
                val owner = account(code, zone)
                val groupId = group(code, owner)
                val localToday = LocalDate.now(zone)
                val response = call(HttpMethod.POST, base, owner.id, values(groupId, localToday))
                val id = data(response).path("promiseId").asString()
                val midnight = java.time.LocalDate.now(java.time.ZoneOffset.UTC).atStartOfDay(java.time.ZoneOffset.UTC).toInstant()
                tx.executeWithoutResult {
                    for (time in listOf(midnight.minusSeconds(1), midnight)) {
                        em.persist(Verification.create(id, "자정 전후에 기록한 실천 인증 내용입니다.", time))
                    }
                }
                val detail = data(call(HttpMethod.GET, "$base/$id", owner.id))
                detail.path("verificationCount").asLong() shouldBe 2L
                detail.path("currentStreakDays").asInt() shouldBe 2
            }
        }

        test("인증, 모임 참여, 소유권과 수정 대상 모임의 참여 상태를 검사한다") {
            val owner = account("owner")
            val friend = account("friend")
            val guest = account("guest")
            val group = group("ABC12345", owner, friend)
            val strangersGroup = group("ABD12345", guest)
            val body = values(group)
            call(HttpMethod.POST, base, null, body).status shouldBe 401
            call(HttpMethod.POST, base, guest.id, body).status shouldBe 403
            val id = data(
                call(HttpMethod.POST, base, owner.id, body),
            ).path("promiseId").asString()
            call(
                HttpMethod.GET,
                "$base/$id",
                guest.id,
            ).status shouldBe 404
            call(
                HttpMethod.PUT,
                "$base/$id",
                friend.id,
                body,
            ).status shouldBe 403
            call(
                HttpMethod.DELETE,
                "$base/$id",
                friend.id,
            ).status shouldBe 403
            call(
                HttpMethod.PUT,
                "$base/$id",
                owner.id,
                values(strangersGroup),
            ).status shouldBe 403
            data(
                call(
                    HttpMethod.GET,
                    "$base/$id",
                    owner.id,
                ),
            ).path("revisionCount").asInt() shouldBe 0
            call(
                HttpMethod.DELETE,
                "$base/$id",
                owner.id,
            ).status shouldBe 200
            call(
                HttpMethod.GET,
                "$base/$id",
                friend.id,
            ).status shouldBe 404
        }

        test("모임을 변경하면 새 모임의 회원에게만 공약이 노출된다") {
            val owner = account("owner")
            val oldFriend = account("old")
            val newFriend = account("new")
            val oldGroup = group("ABC12345", owner, oldFriend)
            val newGroup = group("ABD12345", owner, newFriend)
            val promise = data(
                call(
                    HttpMethod.POST,
                    base,
                    owner.id,
                    values(oldGroup),
                ),
            ).path("promiseId").asString()
            call(
                HttpMethod.PUT,
                "$base/$promise",
                owner.id,
                values(newGroup),
            ).status shouldBe 200
            call(
                HttpMethod.GET,
                "$base/$promise",
                oldFriend.id,
            ).status shouldBe 404
            data(
                call(
                    HttpMethod.GET,
                    "$base/$promise",
                    newFriend.id,
                ),
            ).path("groupId").asString() shouldBe newGroup
        }

        test("공약 생성과 삭제는 모임 잠금을 기다리면서 탈퇴에 필요한 참여 행을 먼저 점유하지 않는다") {
            val owner = account("owner")
            val groupId = group("ABC12345", owner)
            val body = values(groupId)
            val promiseId = data(call(HttpMethod.POST, base, owner.id, body)).path("promiseId").asString()
            val pool = Executors.newSingleThreadExecutor()
            try {
                for (method in listOf(HttpMethod.POST, HttpMethod.DELETE)) {
                    val pending = tx.execute {
                        lockGroupForWithdrawal(groupId)
                        val response = pool.submit(Callable {
                            if (method == HttpMethod.POST) {
                                call(method, base, owner.id, body)
                            } else {
                                call(method, "$base/$promiseId", owner.id)
                            }
                        })
                        awaitBlockedGroupUpdate()
                        em.createNativeQuery("select id from group_members where group_id = :groupId and user_id = :userId for update nowait")
                            .setParameter("groupId", groupId)
                            .setParameter("userId", owner.id)
                            .singleResult
                        response
                    }!!
                    pending.get(15, TimeUnit.SECONDS).status shouldBe if (method == HttpMethod.POST) 201 else 200
                }
            } finally {
                pool.shutdownNow()
                pool.awaitTermination(15, TimeUnit.SECONDS) shouldBe true
            }
        }

        test("큰 ID의 모임에서 작은 ID의 모임으로 공약을 옮길 때 회원탈퇴와 같은 순서로 잠근다") {
            val owner = account("owner")
            val (lowerGroupId, higherGroupId) = listOf(
                group("ABC12345", owner),
                group("ABD12345", owner),
            ).sorted()
            val created = call(
                HttpMethod.POST,
                base,
                owner.id,
                values(higherGroupId),
            )
            created.status shouldBe 201
            val promiseId = data(created).path("promiseId").asString()
            val pool = Executors.newSingleThreadExecutor()
            try {
                val update = tx.execute {
                    // 회원탈퇴가 작은 모임을 잠근 후 다음 모임을 처리하려는 시점이다.
                    lockGroupForWithdrawal(lowerGroupId)
                    val response = pool.submit(Callable {
                        call(
                            HttpMethod.PUT,
                            "$base/$promiseId",
                            owner.id,
                            values(lowerGroupId),
                        )
                    })
                    awaitBlockedGroupUpdate()
                    // 수정 요청이 큰 모임을 먼저 선점했다면 NOWAIT가 여기서 즉시 실패한다.
                    lockGroupForWithdrawal(higherGroupId)
                    response
                }!!
                update.get(15, TimeUnit.SECONDS).status shouldBe 200
            } finally {
                pool.shutdownNow()
                pool.awaitTermination(15, TimeUnit.SECONDS) shouldBe true
            }
            val detail = data(
                call(
                    HttpMethod.GET,
                    "$base/$promiseId",
                    owner.id,
                ),
            )
            detail.path("groupId").asString() shouldBe lowerGroupId
            detail.path("revisionCount").asInt() shouldBe 1
        }

        test("같은 수정을 다시 보내면 한도에 도달한 뒤에도 마지막 성공 상태를 반환한다") {
            val owner = account("owner")
            val group = group("ABC12345", owner)
            val body = values(group)
            val id = data(
                call(HttpMethod.POST, base, owner.id, body),
            ).path("promiseId").asString()
            (1..3).forEach { count ->
                data(
                    call(
                        HttpMethod.PUT,
                        "$base/$id",
                        owner.id,
                        body.copy(title = "변경 $count"),
                    ),
                )
                    .path("revisionCount").asInt() shouldBe count
            }
            val retry = call(
                HttpMethod.PUT,
                "$base/$id",
                owner.id,
                body.copy(title = "  변경 3 "),
            )
            retry.status shouldBe 200
            data(retry).path("revisionCount").asInt() shouldBe 3
        }

        test("동시 수정 중에도 세 번만 적용되고 다음 요청은 한도 오류를 반환한다") {
            val owner = account("owner")
            val group = group("ABC12345", owner)
            val id = data(
                call(
                    HttpMethod.POST,
                    base,
                    owner.id,
                    values(group),
                ),
            ).path("promiseId").asString()
            val pool = Executors.newFixedThreadPool(4)
            try {
                val responses = pool.invokeAll(
                    (1..4).map { attempt ->
                        Callable {
                            call(
                                HttpMethod.PUT,
                                "$base/$id",
                                owner.id,
                                values(group).copy(title = "변경 $attempt"),
                            )
                        }
                    },
                ).map { it.get() }
                responses.map { it.status }.sorted() shouldBe listOf(200, 200, 200, 409)
                json.readTree(responses.single { it.status == 409 }.contentAsByteArray).path("code").asString() shouldBe "PROMISE_REVISION_LIMIT"
            } finally {
                pool.shutdownNow()
            }
            data(
                call(
                    HttpMethod.GET,
                    "$base/$id",
                    owner.id,
                ),
            ).path("revisionCount").asInt() shouldBe 3
        }

        test("공약 제목의 공백을 정리하고 이모지와 저장 길이 초과를 거절한다") {
            val owner = account("owner")
            val group = group("ABC12345", owner)
            val familyEmojis = "👨‍👩‍👧‍👦".repeat(15)
            val original = values(group).copy(title = "  책\u00a0\u00a0읽기  ")
            val created = call(HttpMethod.POST, base, owner.id, original)
            created.status shouldBe 201
            val id = data(created).path("promiseId").asString()

            // U+0344 하나가 NFC에서 결합 문자 두 개로 저장된다. 두 입력 모두 화면에는 한 글자다.
            val overLimit = "1" + "\u0344".repeat(60)
            val atLimit = "1" + "\u0344".repeat(59) + "\u0301"
            for (title in listOf(
                overLimit,
                "1" + "\u0301".repeat(120),
                " ".repeat(120) + "1",
                "독서😀",
                familyEmojis,
                familyEmojis + "가",
                "책\n읽기",
                "가".repeat(16),
            )) {
                val invalid = original.copy(title = title)
                val responses = listOf(
                    call(HttpMethod.POST, base, owner.id, invalid),
                    call(
                        HttpMethod.PUT,
                        "$base/$id",
                        owner.id,
                        invalid,
                    ),
                )
                for (response in responses) {
                    response.status shouldBe 400
                    json.readTree(response.contentAsByteArray).path("code").asString() shouldBe "INVALID_INPUT"
                }
            }
            val unchanged = data(
                call(
                    HttpMethod.GET,
                    "$base/$id",
                    owner.id,
                ),
            )
            unchanged.path("promiseTitle").asString() shouldBe "책 읽기"
            unchanged.path("revisionCount").asInt() shouldBe 0
            call(
                HttpMethod.PUT,
                "$base/$id",
                owner.id,
                original.copy(title = atLimit),
            ).status shouldBe 200
        }

        test("잘못된 제목과 기간은 400이고 종료된 모임에는 새 공약을 만들 수 없다") {
            val owner = account("owner")
            val group = group("ABC12345", owner)
            val body = values(group)
            call(
                HttpMethod.POST,
                base,
                owner.id,
                body.copy(title = "   "),
            ).status shouldBe 400
            call(
                HttpMethod.POST,
                base,
                owner.id,
                body.copy(endsOn = today.plusDays(1)),
            ).status shouldBe 400
            call(
                HttpMethod.POST,
                base,
                owner.id,
                body.copy(startsOn = today.plusDays(31)),
            ).status shouldBe 400
            tx.executeWithoutResult {
                em.find(
                    Group::class.java,
                    group,
                ).markAsEnded(Instant.now())
            }
            call(HttpMethod.POST, base, owner.id, body).status shouldBe 403
        }
    }

    private fun lockGroupForWithdrawal(
        groupId: String,
    ) {
        em.createNativeQuery("select id from groups where id = :groupId for update nowait")
            .setParameter("groupId", groupId).singleResult
    }

    private fun awaitBlockedGroupUpdate() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        val waitingOnThisTransaction = em.createNativeQuery(
            """
                select exists (
                    select 1 from pg_locks
                    where not granted and pg_backend_pid() = any(pg_blocking_pids(pid))
                )
            """.trimIndent(),
        )
        while (System.nanoTime() < deadline) {
            if (waitingOnThisTransaction.singleResult == true) {
                return
            }
            Thread.sleep(20)
        }
        error("공약 수정 요청이 모임 행 잠금을 기다리지 않았습니다.")
    }

    private fun values(
        group: String,
        start: LocalDate = today,
        weekly: Int = 7,
    ): SavePromiseRequest {
        return SavePromiseRequest(group, "  책 읽기  ", weekly, 1, start, null)
    }

    private fun call(
        method: HttpMethod,
        path: String,
        viewerId: String?,
        body: SavePromiseRequest? = null,
    ): MockHttpServletResponse {
        val builder = request(method, path)
        if (viewerId != null) {
            builder.with(jwt().jwt { it.subject(viewerId) })
        }
        if (body != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body))
        }

        return mvc.perform(builder).andReturn().response
    }

    private fun data(
        response: MockHttpServletResponse,
    ): tools.jackson.databind.JsonNode {
        return json.readTree(response.contentAsByteArray).path("data")
    }

    private fun account(
        name: String,
        zone: ZoneId? = null,
    ): User {
        return tx.execute {
            val user = User.create(SocialProvider.GOOGLE, name, name)
            if (zone != null) {
                user.updateTimeZone(zone)
            }
            em.persist(user)
            user
        }
    }

    private fun group(
        code: String,
        vararg members: User,
    ): String {
        return tx.execute {
            val group = Group.create("모임", code, 10)
            em.persist(group)
            members.forEach {
                em.persist(
                    GroupMember.create(group.id, it.id),
                )
            }
            group.id
        }
    }
}
