package proov.domain.verification.dto

import java.time.Instant
import java.time.LocalDate

// 인증 한 건이다. 날짜는 인증할 때 작성자 시간대로 정해 저장한 값을 그대로 읽는다.
data class VerificationRecord(
    val verificationId: String,
    val promiseId: String,
    val content: String?,
    val verifiedAt: Instant,
    val verifiedOn: LocalDate,
)
