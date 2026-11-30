package proov.domain.auth.dto

data class WithdrawalResult(
    val unlinkTaskId: String?,
    val manualRevocationRequired: Boolean,
)
