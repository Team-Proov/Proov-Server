package proov.domain.promise.repository

import com.querydsl.core.types.dsl.Expressions
import com.querydsl.jpa.impl.JPAQueryFactory
import proov.domain.group.entity.QGroup.Companion.group
import proov.domain.group.entity.QGroupMember
import proov.domain.promise.entity.QPromise.Companion.promise
import proov.domain.user.entity.QUser.Companion.user
import proov.domain.verification.entity.QVerification.Companion.verification
import java.time.LocalDate

class PromiseDetailRepositoryImpl(
    private val queryFactory: JPAQueryFactory,
) : PromiseDetailRepository {
    // 작성자의 참여와 요청자의 참여가 같은 모임에 있는 공약만 읽는다.
    override fun findVisibleDetail(
        promiseId: String,
        viewerId: String,
    ): VisiblePromise? {
        val ownerMembership = QGroupMember("ownerMembership")
        val viewerMembership = QGroupMember("viewerMembership")
        val result = queryFactory.select(promise, group, user)
            .from(promise)
            .join(ownerMembership).on(ownerMembership.id.eq(promise.groupMemberId))
            .join(group).on(group.id.eq(ownerMembership.groupId))
            .join(user).on(user.id.eq(ownerMembership.userId))
            .join(viewerMembership).on(viewerMembership.groupId.eq(group.id), viewerMembership.userId.eq(viewerId))
            .where(promise.id.eq(promiseId))
            .fetchOne() ?: return null

        return VisiblePromise.from(result.get(promise)!!, result.get(group)!!, result.get(user)!!)
    }

    // UTC 날짜별 인증 수만 집계한다. 인증 본문 전체가 아닌 날짜별 집계 행으로 누적 수와 연속 일수를 계산한다.
    override fun summarizeActivity(
        promiseId: String,
        today: LocalDate,
    ): PromiseActivity {
        val verifiedOn = Expressions.dateTemplate(LocalDate::class.java, "cast(function('timezone', 'UTC', {0}) as LocalDate)", verification.verifiedAt)
        val verificationCount = verification.id.count()
        val dailyVerifications = queryFactory.select(verifiedOn, verificationCount)
            .from(verification)
            .where(verification.promiseId.eq(promiseId), verification.deletedAt.isNull)
            .groupBy(verifiedOn)
            .orderBy(verifiedOn.desc())
            .fetch()
        val totalCount = dailyVerifications.sumOf { it.get(verificationCount) ?: 0L }
        val verifiedDates = dailyVerifications.mapNotNull { it.get(verifiedOn) }.filter { !it.isAfter(today) }
        val latestDate = verifiedDates.firstOrNull()

        // 오늘과 어제 모두 인증이 없으면 과거에 연속 기록이 있어도 현재 연속 일수는 0이다.
        if (latestDate == null || latestDate.isBefore(today.minusDays(1))) {
            return PromiseActivity(totalCount, 0)
        }

        var expectedDate = latestDate
        var currentStreakDays = 0
        for (verifiedDate in verifiedDates) {
            // 하루가 빠진 지점까지만 현재 연속 기록으로 센다. 같은 날 여러 인증은 집계에서 이미 한 날짜로 묶였다.
            if (verifiedDate != expectedDate) {
                break
            }

            currentStreakDays++
            expectedDate = expectedDate.minusDays(1)
        }

        return PromiseActivity(totalCount, currentStreakDays)
    }
}
