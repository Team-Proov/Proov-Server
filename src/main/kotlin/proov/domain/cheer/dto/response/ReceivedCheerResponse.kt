package proov.domain.cheer.dto.response

import proov.domain.cheer.enums.CheerType
import java.time.Instant

data class ReceivedCheerResponse(
    val type: CheerType,

    val count: Long,

    val lastReceivedAt: Instant,
)
