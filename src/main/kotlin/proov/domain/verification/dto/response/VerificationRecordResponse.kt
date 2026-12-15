package proov.domain.verification.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.s3.dto.response.PhotoResponse
import proov.domain.verification.dto.VerificationCheerCount
import proov.domain.verification.dto.VerificationRecord
import java.time.Instant
import java.time.LocalDate

// 공약 인증 내역과 나의 인증 기록이 같은 모양으로 보여 주는 인증 한 건이다.
class VerificationRecordResponse private constructor(
    val verificationId: String,

    @field:Schema(description = "글 인증 내용. 사진만 선택한 공약의 인증이면 null")
    val content: String?,

    @field:Schema(description = "인증 사진. 글만 선택한 공약의 인증이면 null")
    val photo: PhotoResponse?,

    val verifiedAt: Instant,

    @field:Schema(description = "인증한 순간 작성자의 시간대로 정해 저장한 날짜")
    val verifiedOn: LocalDate,

    @field:Schema(description = "이 인증이 받은 응원의 유형별 건수. 받은 응원이 없으면 빈 목록")
    val cheers: List<VerificationCheerResponse>,
) {
    companion object {
        fun from(
            record: VerificationRecord,
            cheerCounts: List<VerificationCheerCount>,
            photo: PhotoResponse?,
        ): VerificationRecordResponse {
            return VerificationRecordResponse(
                verificationId = record.verificationId,
                content = record.content,
                photo = photo,
                verifiedAt = record.verifiedAt,
                verifiedOn = record.verifiedOn,
                cheers = cheerCounts.map { VerificationCheerResponse.from(it) },
            )
        }
    }
}
