package proov.domain.auth.dto

data class WithdrawalResult(
    val unlinkTaskIds: List<String>,
    val manualRevocationRequired: Boolean,
)
