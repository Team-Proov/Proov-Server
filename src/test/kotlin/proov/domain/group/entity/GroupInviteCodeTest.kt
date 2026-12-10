package proov.domain.group.entity

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.support.TransactionTemplate
import proov.common.IntegrationSpec

@ApplyExtension(SpringExtension::class)
class GroupInviteCodeTest(
    @Autowired private val entityManager: EntityManager,
    @Autowired private val transaction: TransactionTemplate,
) : IntegrationSpec() {
    init {
        test("현재 코드를 교체하고 재조회해도 기존 코드와 새 코드의 발급 이력이 모두 남는다") {
            val previous = "ILOU1234"
            val next = "2026ILOU"
            val groupId = transaction.execute {
                val group = Group.create(name = "아침 모임", inviteCode = previous)
                entityManager.persist(IssuedGroupInviteCode(previous))
                entityManager.persist(group)
                group.id
            }

            transaction.executeWithoutResult {
                val group = entityManager.find(Group::class.java, groupId)
                group.inviteCode shouldBe previous
                entityManager.persist(IssuedGroupInviteCode(next))
                group.replaceInviteCode(next)
            }

            transaction.executeWithoutResult {
                entityManager.find(Group::class.java, groupId).inviteCode shouldBe next
                entityManager.find(IssuedGroupInviteCode::class.java, previous).code shouldBe previous
                entityManager.find(IssuedGroupInviteCode::class.java, next).code shouldBe next
            }
        }

        test("같은 코드나 형식이 잘못된 코드로 교체하면 기존 코드를 유지한다") {
            val group = Group.create(name = "저녁 모임", inviteCode = "ILOU1234")
            listOf("ILOU1234", "ILOU123", "ILOU12345", "ILOU-234", "ilou1234").forEach { code ->
                shouldThrow<IllegalArgumentException> { group.replaceInviteCode(code) }
                group.inviteCode shouldBe "ILOU1234"
            }
        }
    }
}
