package proov.domain.verification.dto.response

import proov.domain.verification.entity.Verification
import java.time.Instant
import java.time.LocalDate

class VerificationCreatedResponse private constructor(
    val verificationId: String,
    val promiseId: String,

    // 인증 등록 요청을 받은 UTC 시각이다.
    val recordedAtUtc: Instant,

    // 같은 시각을 작성자의 시간대로 계산해 확정한 달력 날짜다.
    val authorLocalDate: LocalDate,
) {
    companion object {
        fun from(
            verification: Verification,
        ): VerificationCreatedResponse {
            return VerificationCreatedResponse(
                verificationId = verification.id,
                promiseId = verification.promiseId,
                recordedAtUtc = verification.recordedAtUtc,
                authorLocalDate = verification.authorLocalDate,
            )
        }
    }
}
