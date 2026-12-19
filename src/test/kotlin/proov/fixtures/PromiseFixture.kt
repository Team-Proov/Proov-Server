package proov.fixtures

import proov.domain.promise.entity.Promise
import proov.domain.promise.enums.VerificationMethod
import java.time.LocalDate

// 기본값은 시작일부터 4주 동안 매일 한 번 실천하는 공약이다.
fun promiseFixture(
    groupMemberId: String,
    title: String = "책 읽기",
    startsOn: LocalDate = LocalDate.of(2026, 1, 1),
    endsOn: LocalDate = startsOn.plusDays(27),
    weeklyTargetDays: Int = 7,
    dailyTargetCount: Int = 1,
    verificationMethods: Set<VerificationMethod> = setOf(VerificationMethod.TEXT),
): Promise {
    return Promise.create(groupMemberId, title, weeklyTargetDays, dailyTargetCount, startsOn, endsOn, startsOn, verificationMethods)
}
