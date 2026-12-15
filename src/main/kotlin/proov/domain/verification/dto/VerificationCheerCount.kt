package proov.domain.verification.dto

import proov.domain.cheer.enums.CheerType

// 인증 한 건이 받은 응원을 유형별로 센 결과다. 한 번도 받지 않은 유형은 행이 없다.
data class VerificationCheerCount(
    val verificationId: String,
    val cheerType: CheerType,
    val count: Long,
)
