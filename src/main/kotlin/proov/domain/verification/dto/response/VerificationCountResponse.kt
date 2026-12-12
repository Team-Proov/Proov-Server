package proov.domain.verification.dto.response

class VerificationCountResponse private constructor(
    val verificationCount: Long,
) {
    companion object {
        fun of(
            verificationCount: Long,
        ): VerificationCountResponse {
            return VerificationCountResponse(verificationCount)
        }
    }
}
