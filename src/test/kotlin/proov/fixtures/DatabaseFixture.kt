package proov.fixtures

import jakarta.persistence.EntityManager
import org.springframework.transaction.support.TransactionTemplate
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.promise.entity.Promise
import proov.domain.user.entity.User
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

// 테스트에 필요한 회원, 모임, 공약, 인증을 만들어 DB에 저장하고 ID를 돌려준다.
class DatabaseFixture(
    private val transaction: TransactionTemplate,
    private val entityManager: EntityManager,
    private val clock: Clock,
) {
    // 회원의 소셜 ID와 닉네임, 모임의 초대 코드가 겹치지 않게 번호를 붙인다.
    private var sequence = 0

    fun saveUser(
        timeZone: ZoneId? = null,
    ): String {
        val number = ++sequence
        val user = userFixture(socialId = "social-user-$number", nickname = "회원$number")
        timeZone?.let(user::updateTimeZone)
        save(user)

        return user.id
    }

    fun saveGroup(
        name: String = "책 읽는 모임",
    ): String {
        val group = groupFixture("HM%06d".format(++sequence), name)
        save(group)

        return group.id
    }

    fun joinGroup(
        groupId: String,
        userId: String,
    ): String {
        val groupMember = groupMemberFixture(groupId, userId)
        save(groupMember)

        return groupMember.id
    }

    fun endGroup(
        groupId: String,
    ) {
        transaction.executeWithoutResult { entityManager.find(Group::class.java, groupId).markAsEnded(clock.instant()) }
    }

    fun savePromise(
        groupMemberId: String,
        startsOn: LocalDate,
        endsOn: LocalDate,
        weeklyTargetDays: Int = 7,
        dailyTargetCount: Int = 1,
    ): String {
        val promise = promiseFixture(
            groupMemberId = groupMemberId,
            startsOn = startsOn,
            endsOn = endsOn,
            weeklyTargetDays = weeklyTargetDays,
            dailyTargetCount = dailyTargetCount,
        )
        save(promise)

        return promise.id
    }

    // 실제 등록처럼 공약 작성자의 시간대로 인증 날짜를 정한다.
    fun saveVerification(
        promiseId: String,
        verifiedAt: Instant = clock.instant(),
    ): String {
        return transaction.execute {
            val promise = entityManager.find(Promise::class.java, promiseId)
            val groupMember = entityManager.find(GroupMember::class.java, promise.groupMemberId)
            val author = entityManager.find(User::class.java, groupMember.userId)
            val verification = verificationFixture(promiseId, verifiedAt, authorLocalDate = author.toUserLocalDate(verifiedAt))
            entityManager.persist(verification)

            verification.id
        }
    }

    // 시각이 중요하지 않은 테스트에서 서울 기준 그날 정오에 인증한 것으로 저장한다.
    fun saveVerificationOn(
        promiseId: String,
        date: LocalDate,
    ): String {
        return saveVerification(promiseId, date.atTime(12, 0).atZone(ZoneId.of("Asia/Seoul")).toInstant())
    }

    // 첫날부터 하루에 한 번씩 이어서 인증한다.
    fun saveDailyVerifications(
        promiseId: String,
        firstDate: LocalDate,
        dayCount: Int,
    ) {
        repeat(dayCount) { saveVerificationOn(promiseId, firstDate.plusDays(it.toLong())) }
    }

    fun softDelete(
        entityType: Class<*>,
        id: String,
    ) {
        transaction.executeWithoutResult { entityManager.remove(entityManager.find(entityType, id)) }
    }

    private fun save(
        entity: Any,
    ) {
        transaction.executeWithoutResult { entityManager.persist(entity) }
    }
}
