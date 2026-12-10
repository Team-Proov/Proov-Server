package proov.domain

import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.support.TransactionTemplate
import proov.common.IntegrationSpec
import proov.domain.cheer.entity.Cheer
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.group.entity.IssuedGroupInviteCode
import proov.domain.promise.entity.Promise
import proov.domain.user.entity.User
import proov.domain.verification.entity.Verification
import proov.global.common.entity.TsidEntity

@ApplyExtension(SpringExtension::class)
class DomainEntityIdTest(
    @Autowired private val entityManager: EntityManager,
    @Autowired private val transaction: TransactionTemplate,
) : IntegrationSpec() {
    init {
        test("여섯 도메인 엔티티가 같은 TSID 매핑을 사용하고 저장한 ID로 프록시를 조회한다") {
            val types = listOf(
                User::class.java,
                Group::class.java,
                GroupMember::class.java,
                Promise::class.java,
                Verification::class.java,
                Cheer::class.java,
            )
            types.forEach { type ->
                entityManager.metamodel.entity(type).getId(String::class.java).declaringType.javaType shouldBe TsidEntity::class.java
            }

            entityManager.metamodel.entity(IssuedGroupInviteCode::class.java).getId(String::class.java).name shouldBe "code"

            val id = transaction.execute {
                val group = Group.create(name = "아침 모임", inviteCode = "ABCD1234")
                entityManager.persist(group)
                group.id
            }
            requireNotNull(id).length shouldBe 13

            transaction.executeWithoutResult {
                val reference = entityManager.getReference(Group::class.java, id)
                reference.id shouldBe id
                reference.name shouldBe "아침 모임"
            }
        }
    }
}
