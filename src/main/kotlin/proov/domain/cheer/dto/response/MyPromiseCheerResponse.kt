package proov.domain.cheer.dto.response

import proov.domain.cheer.enums.CheerType
import java.time.Instant

data class MyPromiseCheerResponse(
    val promiseId: String,

    val lastSentType: CheerType?,

    val lastSentAt: Instant?,
)
