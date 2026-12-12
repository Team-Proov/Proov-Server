package proov.domain.group.controller

import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import org.mockito.Mockito
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.context.TestPropertySource
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.bean.override.convention.TestBean
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import proov.common.IntegrationSpec
import proov.config.PhotoSigningTestConfig
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.group.enums.GroupMemberRole
import proov.domain.promise.entity.Promise
import proov.domain.s3.enums.PhotoTargetType
import proov.domain.s3.repository.StoredPhotoRepository
import proov.domain.s3.service.PhotoAttachmentService
import proov.domain.s3.service.PhotoStorageService
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.verification.entity.Verification
import proov.fixtures.createGroupRequestFixture
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

@ApplyExtension(SpringExtension::class)
@Import(PhotoSigningTestConfig::class)
@TestPropertySource(properties = ["proov.s3.bucket=proov-test-photos"])
class GroupReadControllerTest(
    @Autowired private val mvc: MockMvc,
    @Autowired private val json: JsonMapper,
    @Autowired private val em: EntityManager,
    @Autowired private val photoStorage: PhotoStorageService,
    @Autowired private val photoAttachments: PhotoAttachmentService,
    @Autowired transactionManager: PlatformTransactionManager,
) : IntegrationSpec() {
    @field:MockitoSpyBean
    private lateinit var photoRepository: StoredPhotoRepository

    @field:MockitoSpyBean(name = "localPhotoSigner")
    private lateinit var photoSigner: S3Presigner

    private val transaction = TransactionTemplate(transactionManager)
    private val start = LocalDate.of(2026, 12, 2)
    private val midnight get() = clock.instant().minusSeconds(3600)

    @field:TestBean(methodName = "groupReadClock")
    private lateinit var clock: Clock

    init {
        test("목록과 상세는 허용된 모임의 대표, 참여자, 오늘 인증 사진을 종류별 한 번씩 조회한다") {
            val (owner, friend, stranger) = transaction.execute { Triple(user("방장"), user("참여자"), user("다른회원")) }
            val (first, ownerMember) = transaction.execute { group(owner, "사진 모임", "ABCD1111") }
            val (other, _) = transaction.execute { group(owner, "기본 모임", "ABCD2222") }
            val (record, textRecord) = transaction.execute {
                persist(GroupMember.create(first.id, friend.id, GroupMemberRole.MEMBER))
                val promise = persist(Promise.create(ownerMember.id, "걷기", 3, 1, start, start.plusWeeks(4), start))
                verification(promise, clock.instant()) to verification(promise, clock.instant().minusSeconds(1))
            }
            val coverId = attachPhoto(owner.id, PhotoTargetType.ROOM_COVER, first.id)
            val profileId = attachPhoto(friend.id, PhotoTargetType.PROFILE, friend.id)
            val albumId = attachPhoto(owner.id, PhotoTargetType.VERIFICATION, record.id)

            Mockito.clearInvocations(photoRepository)
            val groups = call("/api/v1/groups", owner.id).path("groups").associateBy { it.path("groupId").asString() }
            groups.getValue(first.id).path("coverPhoto").path("photoId").asString() shouldBe coverId.toString()
            groups.getValue(other.id).path("coverPhoto").isNull shouldBe true
            photoQueries() shouldBe listOf(PhotoTargetType.ROOM_COVER to setOf(first.id, other.id))

            Mockito.clearInvocations(photoRepository)
            val detail = call("/api/v1/groups/${first.id}", friend.id)
            detail.path("group").path("coverPhoto").path("url").asString().contains("X-Amz-Signature=") shouldBe true
            val members = detail.path("members").associateBy { it.path("nickname").asString() }
            members.getValue("방장").path("profilePhoto").isNull shouldBe true
            members.getValue("참여자").path("profilePhoto").path("photoId").asString() shouldBe profileId.toString()
            members.getValue("참여자").has("userId") shouldBe false
            val records = detail.path("todayVerifications").associateBy { it.path("verificationId").asString() }
            records.getValue(record.id).path("photos").single().path("photoId").asString() shouldBe albumId.toString()
            records.getValue(textRecord.id).path("photos").size() shouldBe 0
            photoQueries() shouldBe listOf(
                PhotoTargetType.ROOM_COVER to setOf(first.id),
                PhotoTargetType.PROFILE to setOf(owner.id, friend.id),
                PhotoTargetType.VERIFICATION to setOf(record.id, textRecord.id),
            )

            Mockito.clearInvocations(photoRepository)
            call("/api/v1/groups/${other.id}", owner.id)
            photoQueries() shouldBe listOf(PhotoTargetType.ROOM_COVER to setOf(other.id), PhotoTargetType.PROFILE to setOf(owner.id))

            // 외부인 상세와 빈 목록에는 파일 식별자 배열도 서명 URL도 만들지 않는다.
            Mockito.clearInvocations(photoRepository)
            call("/api/v1/groups/${first.id}", stranger.id, 404)
            call("/api/v1/groups", stranger.id).path("groups").size() shouldBe 0
            photoQueries().size shouldBe 0
        }

        test("코드 확인은 사진을 조회하지 않고 유효한 모임 정보 조회에만 대표 사진 URL을 서명한다") {
            val (owner, viewer) = transaction.execute { user("방장") to user("초대회원") }
            val checkPath = "/api/v1/groups/invitations"

            Mockito.clearInvocations(photoRepository, photoSigner)
            postJson(checkPath, viewer.id, mapOf("inviteCode" to "UNKNOWN1"), 404)
            photoQueries().isEmpty() shouldBe true
            Mockito.verifyNoInteractions(photoSigner)

            val group = postJson("/api/v1/groups", owner.id, createGroupRequestFixture(capacity = 1), 201)
            val groupId = group.path("groupId").asString()
            val invite = mapOf("inviteCode" to group.path("inviteCode").asString())
            val infoPath = "/api/v1/groups/$groupId/invitations"
            val defaultInfo = postJson(infoPath, viewer.id, invite)
            defaultInfo.path("isFull").asBoolean() shouldBe true
            defaultInfo.path("coverPhoto").isNull shouldBe true
            Mockito.verifyNoInteractions(photoSigner)

            val photoId = attachPhoto(owner.id, PhotoTargetType.ROOM_COVER, groupId)
            Mockito.clearInvocations(photoRepository, photoSigner)
            val checked = postJson(checkPath, viewer.id, invite)
            checked.properties().map { it.key }.toSet() shouldBe setOf("groupId")
            checked.path("groupId").asString() shouldBe groupId
            photoQueries().isEmpty() shouldBe true
            Mockito.verifyNoInteractions(photoSigner)

            val info = postJson(infoPath, viewer.id, invite)
            info.path("isJoined").asBoolean() shouldBe false
            val cover = info.path("coverPhoto")
            cover.path("photoId").asString() shouldBe photoId.toString()
            val url = URI.create(cover.path("url").asString())
            url.path.endsWith("/photos/${owner.id}/$photoId") shouldBe true
            url.query.contains("X-Amz-Signature=") shouldBe true
            url.query.split('&').contains("X-Amz-Expires=300") shouldBe true
            photoQueries() shouldBe listOf(PhotoTargetType.ROOM_COVER to setOf(groupId))

            val ownerInfo = postJson(infoPath, owner.id, invite)
            ownerInfo.path("isJoined").asBoolean() shouldBe true
            ownerInfo.path("coverPhoto").path("photoId").asString() shouldBe photoId.toString()

            Mockito.clearInvocations(photoRepository, photoSigner)
            postJson(infoPath, viewer.id, mapOf("inviteCode" to "UNKNOWN1"), 409)
            postJson("/api/v1/groups/0000000000000/invitations", viewer.id, invite, 404)
            photoQueries().isEmpty() shouldBe true
            Mockito.verifyNoInteractions(photoSigner)

            transaction.executeWithoutResult { em.find(Group::class.java, groupId).markAsEnded(clock.instant()) }
            Mockito.clearInvocations(photoRepository, photoSigner)
            postJson(infoPath, viewer.id, invite, 409)
            photoQueries().isEmpty() shouldBe true
            Mockito.verifyNoInteractions(photoSigner)
        }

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

    private fun attachPhoto(
        ownerId: String,
        type: PhotoTargetType,
        targetId: String,
    ): UUID {
        val photo = photoStorage.reserve(ownerId)
        photoStorage.markUploaded(ownerId, photo)
        transaction.executeWithoutResult { photoAttachments.attach(ownerId, photo, type, targetId) }

        return photo
    }

    private fun photoQueries(): List<Pair<PhotoTargetType, Set<*>>> {
        return Mockito.mockingDetails(photoRepository).invocations
            .filter { it.method.name == "findAttachments" }
            .map { call -> (call.arguments[0] as PhotoTargetType) to (call.arguments[1] as Collection<*>).toSet() }
    }

    private fun postJson(
        path: String,
        viewerId: String,
        body: Any,
        status: Int = 200,
    ): JsonNode {
        val request = post(path).with(jwt().jwt { it.subject(viewerId) })
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(body))
        val response = mvc.perform(request).andReturn().response
        response.status shouldBe status

        return json.readTree(response.contentAsByteArray).path("data")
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
