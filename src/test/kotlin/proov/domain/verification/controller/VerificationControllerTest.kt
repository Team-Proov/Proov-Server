package proov.domain.verification.controller

import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.transaction.support.TransactionTemplate
import proov.common.IntegrationSpec
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.promise.entity.Promise
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.verification.entity.Verification
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

@ApplyExtension(SpringExtension::class)
class VerificationControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val transaction: TransactionTemplate,
    @Autowired private val entityManager: EntityManager,
) : IntegrationSpec() {
    init {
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

    private fun user(
        nickname: String,
    ): User {
        return transaction.execute {
            val user = User.create(SocialProvider.GOOGLE, nickname, nickname)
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
    ): String {
        return transaction.execute {
            val membership = entityManager.createQuery("from GroupMember where groupId = :groupId and userId = :userId", GroupMember::class.java)
                .setParameter("groupId", groupId).setParameter("userId", userId).singleResult
            val today = LocalDate.now(ZoneOffset.UTC)
            val promise = Promise.create(membership.id, "책 읽기", 7, 1, today, today.plusDays(6), today)
            entityManager.persist(promise)
            promise.id
        }
    }

    private fun verification(
        promiseId: String,
    ): String {
        return transaction.execute {
            val verifiedAt = Instant.now()
            val verifiedOn = verifiedAt.atZone(ZoneId.of("Asia/Seoul")).toLocalDate()
            val verification = Verification.create(promiseId, "오늘의 책 읽기 실천 인증 내용입니다.", verifiedAt, verifiedOn)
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
