package proov.domain.verification.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.verification.dto.PromiseVerificationSummary
import proov.domain.verification.dto.VerificationCursor
import java.time.Instant

// 나의 인증 기록 화면에서 공약 하나로 묶어 보여 주는 인증들이다.
class PromiseVerificationsResponse private constructor(
    val promiseId: String,
    val promiseTitle: String,
    val groupId: String,
    val groupName: String,
    val verificationCount: Long,
    val latestVerifiedAt: Instant,

    @field:Schema(description = "이 공약에 최근에 남긴 인증부터 최대 3건")
    val records: List<VerificationRecordResponse>,

    @field:Schema(description = "네 번째 인증부터 이어 읽을 때 공약 인증 내역 조회 API의 cursor로 보내는 값. 인증이 3건 이하면 null")
    val nextRecordsCursor: String?,
) {
    companion object {
        fun of(
            summary: PromiseVerificationSummary,
            records: List<VerificationRecordResponse>,
            nextRecordsCursor: VerificationCursor?,
        ): PromiseVerificationsResponse {
            return PromiseVerificationsResponse(
                promiseId = summary.promiseId,
                promiseTitle = summary.promiseTitle,
                groupId = summary.groupId,
                groupName = summary.groupName,
                verificationCount = summary.verificationCount,
                latestVerifiedAt = summary.latestVerifiedAt,
                records = records,
                nextRecordsCursor = nextRecordsCursor?.encode(),
            )
        }
    }
}
