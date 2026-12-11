package proov.domain.group.controller

import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.bean.override.convention.TestBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import proov.common.IntegrationSpec
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.group.enums.GroupMemberRole
import proov.domain.promise.entity.Promise
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.verification.entity.Verification
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

@ApplyExtension(SpringExtension::class)
class GroupReadControllerTest(
    @Autowired private val mvc: MockMvc,
    @Autowired private val json: JsonMapper,
    @Autowired private val em: EntityManager,
    @Autowired transactionManager: PlatformTransactionManager,
) : IntegrationSpec() {
    private val transaction = TransactionTemplate(transactionManager)
    private val start = LocalDate.of(2026, 12, 2)
    private val midnight get() = clock.instant().minusSeconds(3600)

    @field:TestBean(methodName = "groupReadClock")
    private lateinit var clock: Clock

    init {
        test("참여한 모임이 없으면 빈 목록이고 로그인이 필요하다") {
            val viewer = transaction.execute { user("회원") }
            val data = call("/api/v1/groups", viewer.id)
            data.path("groups").size() shouldBe 0
            data.path("hasNext").asBoolean() shouldBe false
            call("/api/v1/groups", null, 401)
            call("/api/v1/groups?size=51", viewer.id, 400)
            call("/api/v1/groups?status=UNKNOWN", viewer.id, 400)
        }

        test("진행 모임은 최근 가입순, 종료 모임은 최근 종료순이며 페이지가 겹치지 않는다") {
            val viewer = transaction.execute {
                val member = user("방장")
                group(member, "첫방", "AAAA1111")
                group(member, "둘째방", "AAAA2222")
                group(member, "먼저종료", "AAAA3333").first.markAsEnded(midnight.minusSeconds(500))
                group(member, "최근종료", "AAAA4444").first.markAsEnded(midnight)
                group(
                    user("다른회원"),
                    "미참여",
                    "AAAA5555",
                )
                member
            }
            val first = call("/api/v1/groups?size=1", viewer.id)
            first.path("groups")[0].path("name").asString() shouldBe "둘째방"
            first.path("hasNext").asBoolean() shouldBe true
            val last = call("/api/v1/groups?page=1&size=1", viewer.id)
            last.path("groups")[0].path("name").asString() shouldBe "첫방"
            last.path("hasNext").asBoolean() shouldBe false
            val ended = call("/api/v1/groups?status=ENDED", viewer.id)
            ended.path("groups").toList().map { it.path("name").asString() } shouldBe listOf("최근종료", "먼저종료")
        }

        test("방장 제외 인원과 역할을 구분하고 공약별 전체 목표 대비 평균을 목록과 상세에 동일하게 표시한다") {
            val (owner, friend, group) = transaction.execute {
                val owner = user("방장")
                val friend = user("친구")
                val (group, ownerMember) = group(owner, "독서", "AAAA1111")
                val friendMember = persist(
                    GroupMember.create(group.id, friend.id),
                )
                // 수요일부터 다음 목요일까지 주 3일, 하루 2회다. 두 주의 목표는 각 6회다.
                val ownPromise = persist(
                    Promise.create(
                        ownerMember.id,
                        "독서",
                        3,
                        2,
                        start,
                        start.plusDays(8),
                        start,
                    ),
                )
                repeat(3) {
                    verification(
                        ownPromise,
                        midnight.plusSeconds(it.toLong()),
                    )
                }
                val friendPromise = persist(
                    Promise.create(
                        friendMember.id,
                        "운동",
                        7,
                        1,
                        start,
                        start.plusDays(2),
                        start,
                    ),
                )
                repeat(4) {
                    verification(friendPromise, midnight)
                }
                val deleted = persist(
                    Promise.create(
                        friendMember.id,
                        "삭제 공약",
                        7,
                        1,
                        start,
                        start.plusDays(2),
                        start,
                    ),
                )
                em.remove(deleted)
                Triple(owner, friend, group)
            }
            val listCard = call("/api/v1/groups", owner.id).path("groups")[0]
            val detail = call(
                "/api/v1/groups/${group.id}",
                owner.id,
            )
            listCard shouldBe detail.path("group")
            listCard.path("averageProgressPercent").asInt() shouldBe 63
            listCard.path("memberCountExcludingOwner").asInt() shouldBe 1
            val myPromiseCard = detail.path("myPromises").single()
            myPromiseCard.path("weeklyTargetDays").asInt() shouldBe 3
            myPromiseCard.path("dailyTargetCount").asInt() shouldBe 2
            myPromiseCard.path("progressPercent").asInt() shouldBe 25
            val friendPromiseCard = detail.path("friendPromises").single()
            friendPromiseCard.path("weeklyTargetDays").asInt() shouldBe 7
            friendPromiseCard.path("dailyTargetCount").asInt() shouldBe 1
            friendPromiseCard.path("progressPercent").asInt() shouldBe 100
            detail.path("members").toList().map { it.path("role").asString() } shouldBe listOf("OWNER", "MEMBER")
            val friendDetail = call(
                "/api/v1/groups/${group.id}",
                friend.id,
            )
            friendDetail.path("group").path("myRole").asString() shouldBe "MEMBER"
            val myParticipation = friendDetail.path("members").single {
                it.path("groupMemberId").asString() == friendDetail.path("myGroupMemberId").asString()
            }
            myParticipation.path("role").asString() shouldBe "MEMBER"
            friendDetail.path("myPromises").single().path("title").asString() shouldBe "운동"
        }

        test("회원 현지 자정부터 다음 자정 직전의 인증 중 삭제되지 않은 최신 10개를 제공한다") {
            val (owner, group) = transaction.execute {
                val owner = user("해외회원")
                owner.updateTimeZone(ZoneId.of("America/Los_Angeles"))
                val (group, member) = group(owner, "인증방", "AAAA1111")
                val promise = persist(
                    Promise.create(
                        member.id,
                        "독서",
                        7,
                        1,
                        start,
                        start.plusDays(2),
                        start,
                    ),
                )
                verification(
                    promise,
                    midnight.minusSeconds(1),
                )
                repeat(10) {
                    verification(
                        promise,
                        midnight.plusSeconds(it.toLong()),
                    )
                }
                verification(
                    promise,
                    midnight.plusSeconds(86400),
                )
                val deleted = verification(
                    promise,
                    midnight.plusSeconds(120),
                )
                em.remove(deleted)
                owner to group
            }
            val feed = call(
                "/api/v1/groups/${group.id}",
                owner.id,
            ).path("todayVerifications")
            feed.size() shouldBe 10
            Instant.parse(feed.first().path("verifiedAt").asString()) shouldBe midnight.plusSeconds(9)
            Instant.parse(feed.last().path("verifiedAt").asString()) shouldBe midnight
            transaction.executeWithoutResult {
                val promiseId = feed[0].path("promiseId").asString()
                verification(
                    em.find(
                        Promise::class.java,
                        promiseId,
                    ),
                    midnight.plusSeconds(11),
                )
            }
            val limited = call(
                "/api/v1/groups/${group.id}",
                owner.id,
            ).path("todayVerifications")
            limited.size() shouldBe 10
            Instant.parse(limited.last().path("verifiedAt").asString()) shouldBe midnight.plusSeconds(1)
        }

        test("비참여자와 떠난 참여자에게 상세를 숨기고 방장 계정 탈퇴 후 남은 회원에게 종료 모임을 보여준다") {
            val ids = transaction.execute {
                val owner = user("방장")
                val friend = user("남은회원")
                val former = user("나간회원")
                val stranger = user("다른회원")
                val (group, membership) = group(owner, "기록", "AAAA1111")
                persist(
                    GroupMember.create(group.id, friend.id),
                )
                em.remove(
                    persist(
                        GroupMember.create(group.id, former.id),
                    ),
                )
                group.markAsEnded(midnight)
                em.remove(membership)
                em.remove(owner)
                listOf(group.id, friend.id, former.id, stranger.id)
            }
            val (groupId, friendId, formerId, strangerId) = ids
            call(
                "/api/v1/groups/$groupId",
                null,
                401,
            )
            call(
                "/api/v1/groups/$groupId",
                formerId,
                404,
            )
            call(
                "/api/v1/groups/$groupId",
                strangerId,
                404,
            )
            call("/api/v1/groups/not-an-id", friendId, 400)
            val ended = call("/api/v1/groups?status=ENDED", friendId).path("groups").single()
            ended.path("groupId").asString() shouldBe groupId
            ended.path("ownerNickname").isNull shouldBe true
            ended.path("averageProgressPercent").asInt() shouldBe 0
            call(
                "/api/v1/groups/$groupId",
                friendId,
            ).path("group") shouldBe ended
        }
    }

    private fun call(
        path: String,
        viewerId: String?,
        status: Int = 200,
    ): JsonNode {
        val request = get(path)
        if (viewerId != null) {
            request.with(jwt().jwt { it.subject(viewerId) })
        }
        val response = mvc.perform(request).andReturn().response
        response.status shouldBe status

        return json.readTree(response.contentAsByteArray).path("data")
    }

    private fun user(
        name: String,
    ): User {
        return persist(
            User.create(SocialProvider.GOOGLE, name, name, name),
        )
    }

    private fun group(
        owner: User,
        name: String,
        code: String,
    ): Pair<Group, GroupMember> {
        val group = persist(
            Group.create(name, code, 10),
        )

        return group to persist(
            GroupMember.create(group.id, owner.id, GroupMemberRole.OWNER),
        )
    }

    private fun verification(
        promise: Promise,
        at: Instant,
    ): Verification {
        return persist(
            Verification.create(promise.id, "오늘도 함께한 공약을 꾸준하게 실천했습니다.", at),
        )
    }

    private fun <T : Any> persist(
        entity: T,
    ): T {
        return entity.also(em::persist)
    }

    companion object {
        @JvmStatic
        fun groupReadClock(): Clock {
            return Clock.fixed(
                Instant.parse("2026-12-02T09:00:00Z"),
                ZoneOffset.UTC,
            )
        }
    }
}
