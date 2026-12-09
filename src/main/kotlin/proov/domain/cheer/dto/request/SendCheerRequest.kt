package proov.domain.cheer.dto.request

import jakarta.validation.constraints.Pattern
import proov.domain.cheer.enums.CheerType
import proov.global.common.validation.TsidFormat

data class SendCheerRequest(
    val type: CheerType,

    @field:Pattern(regexp = TsidFormat.PATTERN)
    val verificationId: String? = null,
)
