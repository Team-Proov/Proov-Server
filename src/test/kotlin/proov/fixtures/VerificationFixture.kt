package proov.fixtures

import proov.domain.verification.dto.request.CreateVerificationRequest
import proov.domain.verification.entity.Verification
import proov.global.common.time.TimeZones
import java.time.Instant
import java.time.LocalDate

// 인증 날짜를 지정하지 않으면 기본 시간대로 계산한다.
fun verificationFixture(
    promiseId: String,
    recordedAtUtc: Instant,
    content: String? = "오늘도 책을 읽고 인증 기록을 남겼어요",
    authorLocalDate: LocalDate = recordedAtUtc.atZone(TimeZones.DEFAULT_USER_ZONE).toLocalDate(),
): Verification {
    return Verification.create(promiseId, content, recordedAtUtc, authorLocalDate)
}

fun createVerificationRequestFixture(
    content: String? = "오늘도 약속한 만큼 책을 읽고 기록을 남겼어요.",
    photoId: String? = null,
): CreateVerificationRequest {
    return CreateVerificationRequest(content, photoId)
}
