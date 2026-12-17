package proov.domain.verification.dto.response

import proov.domain.s3.dto.response.PhotoResponse
import proov.domain.verification.dto.projection.VerificationRecordProjection
import java.time.Instant
import java.time.LocalDate

class VerificationRecordResponse private constructor(
    val verificationId: String,
    val content: String?,
    val photo: PhotoResponse?,
    // 인증 등록 요청을 받은 UTC 시각이다.
    val recordedAt: Instant,
    // 등록 당시 작성자의 시간대로 확정한 날짜다. 조회자의 시간대나 이후 회원 설정으로 다시 계산하지 않는다.
    val verificationDate: LocalDate,
    val cheers: List<VerificationCheerResponse>,
) {
    companion object {
        fun from(
            projection: VerificationRecordProjection,
            photo: PhotoResponse?,
        ): VerificationRecordResponse {
            return VerificationRecordResponse(
                verificationId = projection.verificationId,
                content = projection.content,
                photo = photo,
                recordedAt = projection.recordedAt,
                verificationDate = projection.verificationDate,
                cheers = VerificationCheerResponse.listFrom(projection.cheers),
            )
        }
    }
}
