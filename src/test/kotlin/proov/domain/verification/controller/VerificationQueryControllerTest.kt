package proov.domain.verification.controller

import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import jakarta.persistence.EntityManagerFactory
import org.hibernate.SessionFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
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
import proov.domain.s3.entity.StoredPhoto
import proov.domain.s3.enums.PhotoContentType
import proov.domain.s3.enums.PhotoTargetType
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.verification.dto.request.CreateVerificationRequest
import proov.domain.verification.entity.Verification
import proov.global.common.pagination.TimeCursor
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.JsonNode
import java.nio.ByteBuffer
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Base64

@ApplyExtension(SpringExtension::class)
@Import(AdjustableClockConfig::class, FakeS3Config::class)
@TestPropertySource(properties = ["proov.s3.bucket=proov-test-photos"])
class VerificationQueryControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val transaction: TransactionTemplate,
    @Autowired private val entityManager: EntityManager,
    @Autowired private val entityManagerFactory: EntityManagerFactory,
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

        context("공약 인증 내역 조회 API") {
            test("같은 모임 참여자에게 인증 내용과 시각, 날짜, 받은 응원을 최근에 남긴 순서로 반환한다") {
                val owner = user("owner")
                val friend = user("friend")
                val promiseId = promise(group(owner, friend), owner.id)
                val olderVerificationId = verification(promiseId, clock.instant().minusSeconds(60))
                val newerVerificationId = verification(promiseId)
                cheer(friend.id, newerVerificationId, CheerType.CHEER_UP)

                val response = getPage(promiseVerificationsPath(promiseId), friend.id)
                response.status shouldBe 200
                val page = data(response)
                page.properties().map { it.key }.toSet() shouldBe setOf("records", "nextCursor")
                page.path("nextCursor").isNull shouldBe true
                recordIds(page) shouldBe listOf(newerVerificationId, olderVerificationId)

                val record = page.path("records")[0]
                record.properties().map { it.key }.toSet() shouldBe setOf("verificationId", "content", "photo", "recordedAt", "verificationDate", "cheers")
                record.path("content").asString() shouldBe content
                record.path("recordedAt").asString() shouldBe "2026-12-12T03:00:00Z"
                record.path("verificationDate").asString() shouldBe "2026-12-12"
                record.path("cheers").single().properties().map { it.key }.toSet() shouldBe setOf("cheerType", "count")
            }

            test("같은 시각의 인증은 ID 역순으로 정렬하고 커서로 겹치거나 빠지지 않게 이어 읽는다") {
                val owner = user("owner")
                val promiseId = promise(group(owner), owner.id)
                val sameTimeVerificationIds = (1..3).map { verification(promiseId) }
                val olderVerificationIds = (1L..2L).map { verification(promiseId, clock.instant().minusSeconds(it)) }
                val expectedIds = sameTimeVerificationIds.sortedDescending() + olderVerificationIds

                val firstPage = data(getPage(promiseVerificationsPath(promiseId), owner.id, size = "2"))
                recordIds(firstPage) shouldBe expectedIds.take(2)

                // 첫 페이지를 읽은 뒤 새 인증이 생겨도 다음 페이지의 시작 위치는 밀리지 않는다.
                verification(promiseId, clock.instant().plusSeconds(1))
                val secondPage = data(getPage(promiseVerificationsPath(promiseId), owner.id, firstPage.path("nextCursor").asString(), "2"))
                recordIds(secondPage) shouldBe expectedIds.subList(2, 4)
                val lastPage = data(getPage(promiseVerificationsPath(promiseId), owner.id, secondPage.path("nextCursor").asString(), "2"))
                recordIds(lastPage) shouldBe expectedIds.drop(4)
                lastPage.path("nextCursor").isNull shouldBe true
            }

            test("size를 생략하면 20건을 읽고 1건부터 100건까지 요청할 수 있다") {
                val owner = user("owner")
                val promiseId = promise(group(owner), owner.id)
                repeat(21) { verification(promiseId, clock.instant().minusSeconds(it.toLong())) }

                val defaultPage = data(getPage(promiseVerificationsPath(promiseId), owner.id))
                defaultPage.path("records").size() shouldBe 20
                defaultPage.path("nextCursor").isNull shouldBe false
                data(getPage(promiseVerificationsPath(promiseId), owner.id, size = "1")).path("records").size() shouldBe 1
                data(getPage(promiseVerificationsPath(promiseId), owner.id, size = "100")).path("records").size() shouldBe 21
            }

            test("인증마다 받은 응원을 유형별로 세어 응원 카드 순서로 담고 삭제된 응원과 공약에 보낸 응원은 제외한다") {
                val owner = user("owner")
                val friend = user("friend")
                val anotherFriend = user("another")
                val promiseId = promise(group(owner, friend, anotherFriend), owner.id)
                val cheeredVerificationId = verification(promiseId)
                verification(promiseId, clock.instant().minusSeconds(1))
                cheer(friend.id, cheeredVerificationId, CheerType.CHEER_UP)
                cheer(friend.id, cheeredVerificationId, CheerType.GREAT_JOB)
                cheer(anotherFriend.id, cheeredVerificationId, CheerType.GREAT_JOB)
                val deletedCheerId = cheer(anotherFriend.id, cheeredVerificationId, CheerType.KEEP_GOING)
                transaction.executeWithoutResult {
                    entityManager.remove(entityManager.find(Cheer::class.java, deletedCheerId))
                    entityManager.persist(Cheer.createForPromise(friend.id, promiseId, CheerType.CONGRATULATIONS))
                }

                val records = data(getPage(promiseVerificationsPath(promiseId), owner.id)).path("records")
                records[0].path("cheers").values().map { it.path("cheerType").asString() } shouldBe listOf("GREAT_JOB", "CHEER_UP")
                records[0].path("cheers").values().map { it.path("count").asLong() } shouldBe listOf(2L, 1L)
                records[1].path("cheers").isEmpty shouldBe true
            }

            test("인증 날짜는 등록할 때 작성자 시간대로 정한 값을 보여 주고 작성자가 시간대를 옮겨도 바뀌지 않는다") {
                clock.reset(Instant.parse("2026-12-12T22:59:59Z"))
                val romeOwner = user("rome", ZoneId.of("Europe/Rome"))
                val seoulFriend = user("seoul")
                val promiseId = promise(group(romeOwner, seoulFriend), romeOwner.id)

                // 로마의 12일 23:59:59와 13일 0시에 한 건씩 등록한다. 조회하는 친구가 있는 서울은 두 시각 모두 13일 아침이다.
                register(romeOwner.id, promiseId)
                clock.advance(Duration.ofSeconds(1))
                register(romeOwner.id, promiseId)
                verifiedDates(data(getPage(promiseVerificationsPath(promiseId), seoulFriend.id))) shouldBe listOf("2026-12-13", "2026-12-12")

                transaction.executeWithoutResult { entityManager.find(User::class.java, romeOwner.id).updateTimeZone(ZoneId.of("Asia/Seoul")) }
                verifiedDates(data(getPage(promiseVerificationsPath(promiseId), seoulFriend.id))) shouldBe listOf("2026-12-13", "2026-12-12")
                val myRecords = data(getPage(myVerificationsPath, romeOwner.id)).path("promises")[0]
                verifiedDates(myRecords) shouldBe listOf("2026-12-13", "2026-12-12")
            }

            test("모임 밖 회원과 없는 공약은 같은 404로 응답하고 참여가 끝난 회원에게도 내역을 숨긴다") {
                val owner = user("owner")
                val friend = user("friend")
                val outsider = user("outsider")
                val groupId = group(owner, friend)
                val promiseId = promise(groupId, owner.id)
                verification(promiseId)

                for ((userId, targetPromiseId) in listOf(outsider.id to promiseId, owner.id to "not-tsid")) {
                    val response = getPage(promiseVerificationsPath(targetPromiseId), userId)
                    response.status shouldBe 404
                    code(response) shouldBe "PROMISE_NOT_FOUND"
                }
                removeMembership(groupId, friend.id)
                code(getPage(promiseVerificationsPath(promiseId), friend.id)) shouldBe "PROMISE_NOT_FOUND"

                // 작성자가 모임을 나가면 남은 참여자와 작성자 모두 그 공약의 내역을 볼 수 없다.
                val remainingMember = user("remaining")
                transaction.executeWithoutResult { entityManager.persist(GroupMember.create(groupId, remainingMember.id)) }
                removeMembership(groupId, owner.id)
                code(getPage(promiseVerificationsPath(promiseId), remainingMember.id)) shouldBe "PROMISE_NOT_FOUND"
                code(getPage(promiseVerificationsPath(promiseId), owner.id)) shouldBe "PROMISE_NOT_FOUND"
            }

            test("종료된 모임의 내역은 계속 조회할 수 있고 삭제된 인증과 삭제된 공약의 내역은 조회할 수 없다") {
                val owner = user("owner")
                val groupId = group(owner)
                val promiseId = promise(groupId, owner.id)
                val keptVerificationId = verification(promiseId, clock.instant().minusSeconds(1))
                val deletedVerificationId = verification(promiseId)
                transaction.executeWithoutResult {
                    entityManager.find(Group::class.java, groupId).markAsEnded(clock.instant())
                    entityManager.remove(entityManager.find(Verification::class.java, deletedVerificationId))
                }

                val response = getPage(promiseVerificationsPath(promiseId), owner.id)
                response.status shouldBe 200
                recordIds(data(response)) shouldBe listOf(keptVerificationId)

                transaction.executeWithoutResult { entityManager.remove(entityManager.find(Promise::class.java, promiseId)) }
                code(getPage(promiseVerificationsPath(promiseId), owner.id)) shouldBe "PROMISE_NOT_FOUND"
            }
        }

        context("나의 인증 기록 조회 API") {
            test("인증을 남긴 내 공약을 최근에 인증한 순서로 묶고 공약마다 전체 건수와 요청한 최신 세 건을 반환한다") {
                val owner = user("owner")
                val friend = user("friend")
                val groupId = group(owner, friend)
                val activePromiseId = promise(groupId, owner.id, "책 읽기")
                val quietPromiseId = promise(groupId, owner.id, "아침 달리기")
                promise(groupId, owner.id, "인증 없는 공약")
                val activeVerificationIds = (0L..4L).map { verification(activePromiseId, clock.instant().minusSeconds(it)) }
                val quietVerificationIds = (10L..11L).map { verification(quietPromiseId, clock.instant().minusSeconds(it)) }
                verification(promise(groupId, friend.id, "친구 공약"))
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
                latestRecord.properties().map { it.key }.toSet() shouldBe setOf("verificationId", "content", "photo", "recordedAt", "verificationDate", "cheers")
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
                val longPromiseId = promise(groupId, owner.id)
                val shortPromiseId = promise(groupId, owner.id)
                val longVerificationIds = (0L..4L).map { verification(longPromiseId, clock.instant().minusSeconds(it)) }
                (10L..12L).forEach { verification(shortPromiseId, clock.instant().minusSeconds(it)) }

                val page = data(getPage(myVerificationsPath, owner.id, recordSize = "3"))
                promiseIds(page) shouldBe listOf(longPromiseId, shortPromiseId)
                val promises = page.path("promises")
                promises[1].path("records").size() shouldBe 3
                promises[1].path("nextRecordsCursor").isNull shouldBe true

                val nextRecordsCursor = promises[0].path("nextRecordsCursor").asString()
                val olderPage = data(getPage(promiseVerificationsPath(longPromiseId), owner.id, nextRecordsCursor))
                recordIds(olderPage) shouldBe longVerificationIds.drop(3)
                olderPage.path("nextCursor").isNull shouldBe true
            }

            test("공약 묶음도 커서로 이어 읽고 최근 인증 시각이 같으면 공약 ID 역순으로 정렬한다") {
                val owner = user("owner")
                val groupId = group(owner)
                val sameTimePromiseIds = (1..3).map { promise(groupId, owner.id) }
                sameTimePromiseIds.forEach { verification(it) }
                val olderPromiseId = promise(groupId, owner.id)
                verification(olderPromiseId, clock.instant().minusSeconds(60))
                val expectedPromiseIds = sameTimePromiseIds.sortedDescending() + olderPromiseId

                val firstPage = data(getPage(myVerificationsPath, owner.id, size = "2"))
                promiseIds(firstPage) shouldBe expectedPromiseIds.take(2)
                val lastPage = data(getPage(myVerificationsPath, owner.id, firstPage.path("nextCursor").asString(), "2"))
                promiseIds(lastPage) shouldBe expectedPromiseIds.drop(2)
                lastPage.path("nextCursor").isNull shouldBe true
            }

            test("여러 모임의 기록을 함께 반환하고 끝난 공약과 종료된 모임의 기록도 포함한다") {
                val owner = user("owner")
                val ongoingGroupId = group(owner)
                val endedGroupId = group(owner)
                val finishedPromiseId = promise(ongoingGroupId, owner.id, "끝난 공약", today.minusDays(30), today.minusDays(10))
                val endedGroupPromiseId = promise(endedGroupId, owner.id)
                verification(finishedPromiseId, clock.instant().minus(Duration.ofDays(15)))
                verification(endedGroupPromiseId)
                transaction.executeWithoutResult { entityManager.find(Group::class.java, endedGroupId).markAsEnded(clock.instant()) }

                val page = data(getPage(myVerificationsPath, owner.id))
                promiseIds(page) shouldBe listOf(endedGroupPromiseId, finishedPromiseId)
                page.path("promises").values().map { it.path("groupId").asString() } shouldBe listOf(endedGroupId, ongoingGroupId)
            }

            test("공약별 인증 건수는 recordSize로 선택하고 생략하면 기본 20건을 반환한다") {
                val owner = user("owner")
                val promiseId = promise(group(owner), owner.id)
                val ids = (0L..20L).map { verification(promiseId, clock.instant().minusSeconds(it)) }

                val defaultRecords = data(getPage(myVerificationsPath, owner.id)).path("promises")[0]
                recordIds(defaultRecords) shouldBe ids.take(20)
                defaultRecords.path("nextRecordsCursor").isNull shouldBe false

                val smallerRecords = data(getPage(myVerificationsPath, owner.id, recordSize = "1")).path("promises")[0]
                recordIds(smallerRecords) shouldBe ids.take(1)
                val nextCursor = smallerRecords.path("nextRecordsCursor").asString()
                recordIds(data(getPage(promiseVerificationsPath(promiseId), owner.id, nextCursor))) shouldBe ids.drop(1)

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
                val promiseIds = (1..4).map { promise(groupId, owner.id) }
                promiseIds.forEach { promiseId ->
                    (0L..5L).forEach { offset ->
                        val verificationId = verification(promiseId, clock.instant().minusSeconds(offset))
                        CheerType.entries.forEach { cheer(friend.id, verificationId, it) }
                    }
                }

                // 회원과 권한 확인 2회, 인증 및 응원 1회, 페이지 전체의 사진 1회다.
                val promisePage = withQueryCount(4) { getPage(promiseVerificationsPath(promiseIds.first()), owner.id, size = "2") }
                promisePage.status shouldBe 200
                val records = data(promisePage).path("records")
                records.size() shouldBe 2
                records.values().forEach { it.path("cheers").size() shouldBe 4 }

                // 회원 확인과 공약 요약, 전체 인증 및 응원, 전체 사진을 각각 1회 읽는다. 공약 수에 따라 증가하지 않는다.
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
                val keptPromiseId = promise(keptGroupId, owner.id)
                val deletedPromiseId = promise(keptGroupId, owner.id)
                val emptiedPromiseId = promise(keptGroupId, owner.id)
                val keptVerificationId = verification(keptPromiseId, clock.instant().minusSeconds(1))
                val deletedVerificationId = verification(keptPromiseId)
                val onlyVerificationId = verification(emptiedPromiseId)
                verification(deletedPromiseId)
                verification(promise(leftGroupId, owner.id))
                verification(promise(deletedGroupId, owner.id))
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
                promise(groupId, owner.id)
                verification(promise(groupId, friend.id))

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
                val promiseId = promise(groupId, owner.id, "아침 달리기")
                val verificationId = verification(promiseId)
                cheer(friend.id, verificationId, CheerType.CHEER_UP)
                cheer(friend.id, verificationId, CheerType.GREAT_JOB)

                val response = getVerification(verificationId, owner.id)
                response.status shouldBe 200
                val detail = data(response)
                detail.properties().map { it.key }.toSet() shouldBe setOf(
                    "verificationId", "promiseId", "promiseTitle", "groupId", "groupName", "ownerNickname", "isMine",
                    "content", "photo", "recordedAt", "verificationDate", "cheers",
                )
                detail.path("photo").isNull shouldBe true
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

            test("삭제된 응원과 공약에 보낸 응원은 세지 않고 인증 날짜는 작성자가 시간대를 옮겨도 등록할 때 정한 값 그대로다") {
                clock.reset(Instant.parse("2026-12-12T22:59:59Z"))
                val owner = user("owner", ZoneId.of("Europe/Rome"))
                val friend = user("friend")
                val promiseId = promise(group(owner, friend), owner.id)
                register(owner.id, promiseId)
                val verificationId = recordIds(data(getPage(promiseVerificationsPath(promiseId), owner.id))).single()
                cheer(friend.id, verificationId, CheerType.KEEP_GOING)
                val deletedCheerId = cheer(friend.id, verificationId, CheerType.KEEP_GOING)
                transaction.executeWithoutResult {
                    entityManager.remove(entityManager.find(Cheer::class.java, deletedCheerId))
                    entityManager.persist(Cheer.createForPromise(friend.id, promiseId, CheerType.CONGRATULATIONS))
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
                val verificationId = verification(promise(groupId, owner.id))

                for ((userId, targetVerificationId) in listOf(outsider.id to verificationId, owner.id to "not-tsid")) {
                    val response = getVerification(targetVerificationId, userId)
                    response.status shouldBe 404
                    code(response) shouldBe "VERIFICATION_NOT_FOUND"
                }
                removeMembership(groupId, friend.id)
                code(getVerification(verificationId, friend.id)) shouldBe "VERIFICATION_NOT_FOUND"

                // 작성자가 모임을 나가면 남은 참여자와 작성자 모두 그 인증을 볼 수 없다.
                val remainingMember = user("remaining")
                transaction.executeWithoutResult { entityManager.persist(GroupMember.create(groupId, remainingMember.id)) }
                removeMembership(groupId, owner.id)
                code(getVerification(verificationId, remainingMember.id)) shouldBe "VERIFICATION_NOT_FOUND"
                code(getVerification(verificationId, owner.id)) shouldBe "VERIFICATION_NOT_FOUND"
            }

            test("종료된 모임의 인증은 계속 조회할 수 있고 삭제된 인증과 공약, 모임의 인증은 조회할 수 없다") {
                val owner = user("owner")
                val groupId = group(owner)
                val promiseId = promise(groupId, owner.id)
                val verificationId = verification(promiseId)
                val deletedVerificationId = verification(promiseId)
                val deletedPromiseId = promise(groupId, owner.id)
                val deletedPromiseVerificationId = verification(deletedPromiseId)
                val deletedGroupId = group(owner)
                val deletedGroupVerificationId = verification(promise(deletedGroupId, owner.id))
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
                val verificationId = verification(promise(group(owner), owner.id))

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
                val bothPhotoId = photo(owner.id, bothVerificationId)
                val photoId = photo(owner.id, photoVerificationId)

                val records = data(getPage(promiseVerificationsPath(promiseId), friend.id)).path("records")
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
                val discardedPhotoId = photo(owner.id, verificationId)
                transaction.executeWithoutResult {
                    entityManager.find(StoredPhoto::class.java, discardedPhotoId).discard()
                    val profilePhoto = StoredPhoto.create(owner.id, PhotoContentType.JPEG, 1_000, clock.instant())
                    profilePhoto.markUploaded()
                    profilePhoto.attachTo(PhotoTargetType.PROFILE, verificationId)
                    entityManager.persist(profilePhoto)
                }

                data(getVerification(verificationId, owner.id)).path("photo").isNull shouldBe true
                data(getPage(promiseVerificationsPath(promiseId), owner.id)).path("records")[0].path("photo").isNull shouldBe true
            }
        }

        context("인증 기록 조회 요청 검증") {
            test("size가 1부터 100 사이가 아니거나 서버가 내려준 형식이 아닌 커서는 400으로 응답한다") {
                val owner = user("owner")
                val promiseId = promise(group(owner), owner.id)
                verification(promiseId)
                val invalidCursors = listOf(
                    "invalid",
                    "",
                    "2026-12-12T03:00:00Z",
                    "2026-12-12T03:00:00Z_",
                    "2026-12-12_0KZ8Q3V7R2M4T",
                    "_0KZ8Q3V7R2M4T",
                    "1969-12-31T23:59:59Z_0KZ8Q3V7R2M4T",
                    "+10000-01-01T00:00:00Z_0KZ8Q3V7R2M4T",
                    encodedCursor(-1L, "any-id".toByteArray()),
                    encodedCursor(0L, byteArrayOf()),
                    encodedCursor(0L, byteArrayOf(0xC3.toByte())),
                    encodedCursor(0L, byteArrayOf(0)),
                )

                for (path in listOf(promiseVerificationsPath(promiseId), myVerificationsPath)) {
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

            test("공통 커서는 TSID가 아닌 ID와 마이크로초 시각도 잃지 않고 이어 읽는다") {
                val owner = user("owner")
                val promiseId = promise(group(owner), owner.id)
                val timestamp = clock.instant().plusNanos(123456000)
                val ids = listOf(verification(promiseId, timestamp), verification(promiseId, timestamp.minusNanos(1000)))

                val first = data(getPage(promiseVerificationsPath(promiseId), owner.id, size = "1"))
                val cursor = first.path("nextCursor").asString()
                TimeCursor.parse(cursor).timestamp shouldBe timestamp
                recordIds(data(getPage(promiseVerificationsPath(promiseId), owner.id, cursor))) shouldBe ids.drop(1)

                val sharedCursor = TimeCursor.of(timestamp, "string-id_with-한글")
                val decodedCursor = TimeCursor.parse(sharedCursor.encode())
                decodedCursor.timestamp shouldBe timestamp
                decodedCursor.id shouldBe sharedCursor.id

                // 커서의 정수 표현 범위 끝에서도 잘못된 DB timestamp 입력 오류가 나지 않는다.
                getPage(promiseVerificationsPath(promiseId), owner.id, encodedCursor(Long.MAX_VALUE, "arbitrary-id".toByteArray())).status shouldBe 200
                getPage(myVerificationsPath, owner.id, encodedCursor(Long.MAX_VALUE, "arbitrary-id".toByteArray())).status shouldBe 200
            }

            test("로그인하지 않았거나 토큰의 회원이 없으면 401로 응답한다") {
                val owner = user("owner")
                val promiseId = promise(group(owner), owner.id)

                for (path in listOf(promiseVerificationsPath(promiseId), myVerificationsPath)) {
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

    private fun encodedCursor(
        epochMicros: Long,
        idBytes: ByteArray,
    ): String {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(ByteBuffer.allocate(Long.SIZE_BYTES + idBytes.size).putLong(epochMicros).put(idBytes).array())
    }

    private fun promiseVerificationsPath(
        promiseId: String,
    ): String {
        return "/api/v1/promises/$promiseId/verifications"
    }

    private fun getVerification(
        verificationId: String,
        userId: String?,
    ): MockHttpServletResponse {
        return getPage("/api/v1/verifications/$verificationId", userId)
    }

    // 서버가 내려준 커서를 그대로 돌려보내 이어 읽는다.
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

    // 날짜를 서버가 정하도록 인증을 등록 API로 만든다.
    private fun register(
        userId: String,
        promiseId: String,
    ) {
        val request = post(promiseVerificationsPath(promiseId)).with(jwt().jwt { it.subject(userId) })
            .contentType(MediaType.APPLICATION_JSON).content(jsonMapper.writeValueAsBytes(CreateVerificationRequest(content)))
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
            val group = Group.create("책 읽는 모임", "VR%06d".format(++groupSequence), 10)
            entityManager.persist(group)
            users.forEach { entityManager.persist(GroupMember.create(group.id, it.id)) }
            group.id
        }
    }

    private fun promise(
        groupId: String,
        userId: String,
        title: String = "책 읽기",
        startsOn: LocalDate = today,
        endsOn: LocalDate = startsOn.plusDays(27),
    ): String {
        return transaction.execute {
            val promise = Promise.create(membership(groupId, userId).id, title, 7, 1, startsOn, endsOn, startsOn)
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
            val verificationDate = recordedAt.atZone(ZoneId.of("Asia/Seoul")).toLocalDate()
            val verification = Verification.create(promiseId, content, recordedAt, verificationDate)
            entityManager.persist(verification)
            verification.id
        }
    }

    // 업로드를 마친 사진을 인증에 연결한 상태로 직접 저장한다.
    private fun photo(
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
            val cheer = Cheer.createForVerification(senderUserId, verification, cheerType)
            entityManager.persist(cheer)
            cheer.id
        }
    }

    private fun removeMembership(
        groupId: String,
        userId: String,
    ) {
        transaction.executeWithoutResult { entityManager.remove(membership(groupId, userId)) }
    }

    private fun membership(
        groupId: String,
        userId: String,
    ): GroupMember {
        return entityManager.createQuery("from GroupMember where groupId = :groupId and userId = :userId", GroupMember::class.java)
            .setParameter("groupId", groupId).setParameter("userId", userId).singleResult
    }
}
