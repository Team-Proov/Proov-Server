package proov.domain.verification.dto.response

import proov.domain.cheer.enums.CheerType
import proov.domain.verification.dto.VerificationCheerCount

class VerificationCheerResponse private constructor(
    val cheerType: CheerType,
    val count: Long,
) {
    companion object {
        fun from(
            cheerCount: VerificationCheerCount,
        ): VerificationCheerResponse {
            return VerificationCheerResponse(cheerCount.cheerType, cheerCount.count)
        }
    }
}
