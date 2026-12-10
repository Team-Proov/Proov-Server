package proov.domain.verification.controller

import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.transaction.support.TransactionTemplate
import proov.common.IntegrationSpec
import proov.config.PhotoSigningTestConfig
import proov.config.VerificationClockConfig
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import proov.domain.cheer.entity.Cheer
import proov.domain.cheer.enums.CheerType
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.group.event.GroupMemberRecordsRemoved
import proov.domain.promise.entity.Promise
import proov.domain.promise.enums.VerificationMode
import proov.domain.s3.repository.StoredPhotoRepository
import proov.domain.s3.service.PhotoStorageService
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.verification.entity.Verification
import proov.domain.verification.service.VerificationService
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

@ApplyExtension(SpringExtension::class)
@Import(VerificationClockConfig::class, PhotoSigningTestConfig::class)
@TestPropertySource(properties = ["proov.s3.bucket=proov-test-photos"])
class VerificationControllerTest(
    @Autowired private val mvc: MockMvc,
    @Autowired private val json: JsonMapper,
    @Autowired private val tx: TransactionTemplate,
    @Autowired private val em: EntityManager,
    @Autowired private val clock: Clock,
    @Autowired private val service: VerificationService,
    @Autowired private val photos: PhotoStorageService,
    @Autowired private val storedPhotos: StoredPhotoRepository,
    @Autowired private val events: ApplicationEventPublisher,
) : IntegrationSpec() {
    private val text = "오늘도 약속대로 삼십 분 동안 걸었습니다."
    private val myHistory = "/api/v1/users/me/verifications"
    private val seoul = ZoneId.of("Asia/Seoul")

    init {
        test("완료 결과는 현재 인증 전후 달성률과 회원 현지 날짜의 오늘 횟수를 반환한다") {
            val zone = ZoneId.of("America/Los_Angeles")
            val owner = account("progress-owner", zone)
            val group = group("ABC12345", owner)
            val day = clock.instant().atZone(zone).toLocalDate()
            val promise = promise(group, owner, start = day.minusDays(1), end = day.plusDays(1))
            val startOfDay = day.atStartOfDay(zone).toInstant()
            tx.executeWithoutResult {
                em.persist(Verification.create(promise, text, startOfDay.minusSeconds(1)))
                em.persist(Verification.create(promise, text, startOfDay))
            }

            val result = data(call(HttpMethod.POST, url(promise), owner, text))
            result.path("todayVerificationCount").asInt() shouldBe 2
            result.path("dailyTargetCount").asInt() shouldBe 1
            result.path("previousAchievementRate").asInt() shouldBe 67
            result.path("achievementRate").asInt() shouldBe 100
            val beyondGoal = data(call(HttpMethod.POST, url(promise), owner, text))
            beyondGoal.path("todayVerificationCount").asInt() shouldBe 3
            beyondGoal.path("previousAchievementRate").asInt() shouldBe 100
            beyondGoal.path("achievementRate").asInt() shouldBe 100
        }

        test("상세 화면은 같은 모임에서만 열리고 인증에 받은 응원과 작성자를 반환한다") {
            val owner = account("detail-owner")
            val friend = account("detail-friend")
            val stranger = account("detail-stranger")
            val group = group("ABC12345", owner, friend)
            val promise = promise(group, owner)
            val id = data(call(HttpMethod.POST, url(promise), owner, text)).path("verificationId").asString()
            tx.executeWithoutResult {
                em.persist(Cheer.createForVerification(friend, em.find(Verification::class.java, id), CheerType.KEEP_GOING))
            }

            val path = "/api/v1/verifications/$id"
            call(HttpMethod.GET, path, null).status shouldBe 401
            call(HttpMethod.GET, path, stranger).status shouldBe 404
            val detail = data(call(HttpMethod.GET, path, friend))
            detail.path("mine").asBoolean() shouldBe false
            detail.path("ownerNickname").asString() shouldBe "detail-owner"
            val record = detail.path("record")
            record.path("verificationId").asString() shouldBe id
            record.path("content").asString() shouldBe text
            record.path("cheers").single().path("type").asString() shouldBe "KEEP_GOING"
            data(call(HttpMethod.GET, path, owner)).path("mine").asBoolean() shouldBe true

            tx.executeWithoutResult { em.remove(membership(group, friend)) }
            call(HttpMethod.GET, path, friend).status shouldBe 404
            tx.executeWithoutResult { em.remove(em.find(Verification::class.java, id)) }
            call(HttpMethod.GET, path, owner).status shouldBe 404
        }

        test("인증 상세는 공약 응원이나 다른 회원의 응원을 섞지 않고 내가 그 인증에 마지막으로 보낸 응원을 반환한다") {
            val owner = account("cheer-owner")
            val friend = account("cheer-friend")
            val other = account("cheer-other")
            val groupId = group("ABC12345", owner, friend, other)
            val promiseId = promise(groupId, owner)
            val recordId = data(call(HttpMethod.POST, url(promiseId), owner, text)).path("verificationId").asString()
            val secondRecordId = data(call(HttpMethod.POST, url(promiseId), owner, text)).path("verificationId").asString()
            val path = "/api/v1/verifications/$recordId"
            tx.executeWithoutResult {
                val record = em.find(Verification::class.java, recordId)
                val secondRecord = em.find(Verification::class.java, secondRecordId)
                em.persist(Cheer.createForPromise(friend, promiseId, CheerType.GREAT_JOB))
                em.persist(Cheer.createForVerification(friend, secondRecord, CheerType.CONGRATULATIONS))
                em.persist(Cheer.createForVerification(other, record, CheerType.CHEER_UP))
            }

            data(call(HttpMethod.GET, path, friend)).path("myLastCheer").isNull shouldBe true
            data(call(HttpMethod.GET, path, other)).path("myLastCheer").path("type").asString() shouldBe "CHEER_UP"

            val latestId = tx.execute {
                val record = em.find(Verification::class.java, recordId)
                val first = Cheer.createForVerification(friend, record, CheerType.KEEP_GOING)
                em.persist(first)
                em.flush()
                em.createNativeQuery("update cheers set created_at = :time where id = :id")
                    .setParameter("time", Instant.EPOCH)
                    .setParameter("id", first.id)
                    .executeUpdate()
                val latest = Cheer.createForVerification(friend, record, CheerType.GREAT_JOB)
                em.persist(latest)
                latest.id
            }
            val expectedTime = tx.execute { em.find(Cheer::class.java, latestId).createdAt }
            val myCheer = data(call(HttpMethod.GET, path, friend)).path("myLastCheer")
            myCheer.path("type").asString() shouldBe "GREAT_JOB"
            Instant.parse(myCheer.path("sentAt").asString()) shouldBe expectedTime
            data(call(HttpMethod.GET, path, owner)).path("myLastCheer").isNull shouldBe true
        }

        test("공약에서 선택한 인증 입력을 모두 제출하고 내 사진만 연결한다") {
            val owner = account("photo-owner")
            val friend = account("photo-friend")
            val stranger = account("photo-stranger")
            val group = group("ABC12345", owner, friend)
            val camera = promise(group, owner, mode = VerificationMode.PHOTO)
            val both = promise(group, owner, mode = VerificationMode.TEXT_AND_PHOTO)
            val written = promise(group, owner)
            val photo = photos.reserve(owner)
            val foreign = photos.reserve(friend)
            photos.markUploaded(friend, foreign)

            call(HttpMethod.POST, url(camera), owner, text).status shouldBe 400
            call(HttpMethod.POST, url(written), owner, text, photo).status shouldBe 400
            call(HttpMethod.POST, url(both), owner, text).status shouldBe 400
            call(HttpMethod.POST, url(both), owner, photoId = photo).status shouldBe 400
            call(HttpMethod.POST, url(camera), owner, photoId = foreign).status shouldBe 404
            call(HttpMethod.POST, url(camera), owner, photoId = photo).status shouldBe 404
            count() shouldBe 0L
            completed(owner) shouldBe false

            photos.markUploaded(owner, photo)
            call(HttpMethod.POST, url(camera), owner, photoId = photo).status shouldBe 201
            completed(owner) shouldBe true
            call(HttpMethod.POST, url(both), owner, text, photo).status shouldBe 409
            count() shouldBe 1L
            val second = photos.reserve(owner)
            photos.markUploaded(owner, second)
            call(HttpMethod.POST, url(both), owner, text, second).status shouldBe 201

            val photoRecord = data(call(HttpMethod.GET, url(camera), friend)).path("records").single()
            photoRecord.hasNonNull("content") shouldBe false
            photoRecord.path("photo").path("photoId").asString() shouldBe photo.toString()
            val detailPath = "/api/v1/verifications/${photoRecord.path("verificationId").asString()}"
            data(call(HttpMethod.GET, detailPath, friend)).path("record").path("photo").path("photoId").asString() shouldBe photo.toString()
            URI.create(photoRecord.path("photo").path("url").asString()).query.contains("X-Amz-Expires=300") shouldBe true
            call(HttpMethod.GET, url(camera), stranger).status shouldBe 404
            data(call(HttpMethod.GET, myHistory, stranger)).path("records").isEmpty shouldBe true
            val grouped = data(call(HttpMethod.GET, "$myHistory/by-promise", owner)).path("groups").values()
                .single { it.path("promiseId").asString() == both }.path("records").single()
            grouped.path("content").asString() shouldBe text
            grouped.path("photo").path("photoId").asString() shouldBe second.toString()
            data(call(HttpMethod.GET, myHistory, owner)).path("records").size() shouldBe 2
        }

        test("공약과 참여 기록을 지우면 그 대상의 사진만 삭제 대기 상태로 바뀐다") {
            val owner = account("removal-owner")
            val groupId = group("ABC12345", owner)
            val first = promise(groupId, owner, mode = VerificationMode.PHOTO)
            val second = promise(groupId, owner, mode = VerificationMode.PHOTO)
            val memberId = tx.execute { membership(groupId, owner).id }
            val firstPhoto = photos.reserve(owner)
            val secondPhoto = photos.reserve(owner)
            photos.markUploaded(owner, firstPhoto)
            photos.markUploaded(owner, secondPhoto)
            call(HttpMethod.POST, url(first), owner, photoId = firstPhoto).status shouldBe 201
            call(HttpMethod.POST, url(second), owner, photoId = secondPhoto).status shouldBe 201

            call(HttpMethod.DELETE, "/api/v1/promises/$first", owner).status shouldBe 200
            storedPhotos.findById(firstPhoto).orElseThrow().deleting shouldBe true
            storedPhotos.findById(secondPhoto).orElseThrow().deleting shouldBe false
            tx.executeWithoutResult {
                events.publishEvent(GroupMemberRecordsRemoved(memberId))
                it.setRollbackOnly()
            }
            storedPhotos.findById(secondPhoto).orElseThrow().deleting shouldBe false

            tx.executeWithoutResult {
                em.createNativeQuery("update verifications set deleted_at = current_timestamp").executeUpdate()
                events.publishEvent(GroupMemberRecordsRemoved(memberId))
            }
            storedPhotos.findById(secondPhoto).orElseThrow().deleting shouldBe true
        }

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
        photoId: UUID? = null,
    ): MockHttpServletResponse {
        val builder = request(method, path)
        if (account != null) {
            builder.with(jwt().jwt { it.subject(account) })
        }
        if (method == HttpMethod.POST) {
            val body = mapOf("content" to content, "photoId" to photoId).filterValues { it != null }
            builder.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body))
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
        mode: VerificationMode = VerificationMode.TEXT,
    ): String {
        return tx.execute {
            val promise = Promise.create(membership(groupId, owner).id, title, 7, 1, start, end, start, mode)
            em.persist(promise)
            promise.id
        }
    }
}
