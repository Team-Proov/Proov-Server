package proov.domain.verification.dto.response

import proov.domain.s3.dto.response.PhotoResponse
import proov.domain.verification.dto.projection.PromiseVerificationsProjection
import java.time.Instant

class PromiseVerificationsResponse private constructor(
    val promiseId: String,
    val promiseTitle: String,
    val groupId: String,
    val groupName: String,
    val verificationCount: Long,
    val latestRecordedAt: Instant,
    val records: List<VerificationRecordResponse>,
    val nextRecordsCursor: String?,
) {
    companion object {
        fun from(
            projection: PromiseVerificationsProjection,
            photos: Map<String, List<PhotoResponse>>,
        ): PromiseVerificationsResponse {
            val summary = projection.summary

            return PromiseVerificationsResponse(
                promiseId = summary.promiseId,
                promiseTitle = summary.promiseTitle,
                groupId = summary.groupId,
                groupName = summary.groupName,
                verificationCount = summary.verificationCount,
                latestRecordedAt = summary.latestRecordedAt,
                records = projection.records.items.map { VerificationRecordResponse.from(it, photos[it.verificationId]?.firstOrNull()) },
                nextRecordsCursor = projection.records.nextCursor?.encode(),
            )
        }
    }
}
