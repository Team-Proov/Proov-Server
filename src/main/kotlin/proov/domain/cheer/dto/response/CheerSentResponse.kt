package proov.domain.cheer.dto.response

import proov.domain.cheer.entity.Cheer
import proov.domain.cheer.enums.CheerType
import java.time.Instant

class CheerSentResponse private constructor(
    val cheerId: String,
    val promiseId: String,
    val verificationId: String?,
    val cheerType: CheerType,
    val sentAt: Instant,
) {
    companion object {
        fun from(
            cheer: Cheer,
        ): CheerSentResponse {
            return CheerSentResponse(cheer.id, cheer.promiseId, cheer.verificationId, cheer.type, cheer.sentAt)
        }
    }
}
