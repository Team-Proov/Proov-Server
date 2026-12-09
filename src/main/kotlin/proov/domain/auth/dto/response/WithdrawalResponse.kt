package proov.domain.auth.dto.response

import com.fasterxml.jackson.annotation.JsonInclude
import proov.domain.auth.enums.RevocationStatus

@JsonInclude(JsonInclude.Include.NON_NULL)
class WithdrawalResponse private constructor(
    val revocationStatus: RevocationStatus,
    val revocationUrl: String?,
) {
    companion object {
        fun from(
            revocationStatus: RevocationStatus,
            revocationUrl: String? = null,
        ): WithdrawalResponse {
            return WithdrawalResponse(revocationStatus, revocationUrl)
        }
    }
}
