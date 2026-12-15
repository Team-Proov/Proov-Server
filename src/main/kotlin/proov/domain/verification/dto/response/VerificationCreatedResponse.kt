package proov.domain.verification.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.verification.entity.Verification
import java.time.Instant
import java.time.LocalDate

// 인증 완료 화면이 등록 시각과 날짜를 다시 조회하지 않고 그대로 사용한다.
class VerificationCreatedResponse private constructor(
    val verificationId: String,
    val promiseId: String,
    val verifiedAt: Instant,

    @field:Schema(description = "인증 시각을 작성자 시간대로 바꾼 날짜")
    val verifiedOn: LocalDate,
) {
    companion object {
        fun from(
            verification: Verification,
            verifiedOn: LocalDate,
        ): VerificationCreatedResponse {
            return VerificationCreatedResponse(
                verificationId = verification.id,
                promiseId = verification.promiseId,
                verifiedAt = verification.verifiedAt,
                verifiedOn = verifiedOn,
            )
        }
    }
}
