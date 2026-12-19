package proov.fixtures

import proov.domain.cheer.dto.request.SendCheerRequest
import proov.domain.cheer.entity.Cheer
import proov.domain.cheer.enums.CheerType
import proov.domain.verification.entity.Verification
import proov.global.common.time.TimeZones
import java.time.Instant
import java.time.LocalDate

// 응원 테스트에 필요한 모임, 받는 회원과 보내는 회원, 공약과 인증의 ID다.
data class CheerTargetFixture(
    val ownerUserId: String,
    val senderUserId: String,
    val groupId: String,
    val ownerGroupMemberId: String,
    val senderGroupMemberId: String,
    val promiseId: String,
    val verificationId: String,
)

fun promiseCheerFixture(
    senderUserId: String,
    promiseId: String,
    cheerType: CheerType = CheerType.CHEER_UP,
    sentAt: Instant = Instant.now(),
    promiseCheerDate: LocalDate = sentAt.atZone(TimeZones.DEFAULT_USER_ZONE).toLocalDate(),
): Cheer {
    return Cheer.createForPromise(senderUserId, promiseId, cheerType, sentAt, promiseCheerDate)
}

fun verificationCheerFixture(
    senderUserId: String,
    verification: Verification,
    cheerType: CheerType = CheerType.CHEER_UP,
    sentAt: Instant = Instant.now(),
): Cheer {
    return Cheer.createForVerification(senderUserId, verification, cheerType, sentAt)
}

fun sendCheerRequestFixture(
    cheerType: CheerType = CheerType.CHEER_UP,
): SendCheerRequest {
    return SendCheerRequest(cheerType)
}
