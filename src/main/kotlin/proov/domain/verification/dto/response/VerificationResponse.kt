package proov.domain.verification.dto.response

import proov.domain.s3.dto.response.PhotoResponse
import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.verification.dto.projection.VerificationProjection
import java.time.Instant
import java.time.LocalDate

// 인증 한 건과 그 인증이 받은 응원이다. 공약 인증 내역과 나의 인증 기록의 records에 같은 모양으로 담긴다.
class VerificationResponse private constructor(
    val verificationId: String,
    // 사진만 고른 공약의 인증은 내용이 없어 null이다.
    val content: String?,
    // 인증에 붙인 사진 한 장이다. 사진이 없는 인증은 null이다.
    val photo: PhotoResponse?,
    // 인증 등록 요청을 받은 UTC 시각이다.
    val recordedAt: Instant,
    // 등록 당시 작성자의 시간대로 확정한 날짜다. 조회자의 시간대나 이후 회원 설정으로 다시 계산하지 않는다.
    val verificationDate: LocalDate,
    val cheers: List<VerificationCheerCountResponse>,
    @field:Schema(description = "요청한 회원이 이 인증에 응원을 보낸 적이 있는지 여부")
    val cheered: Boolean,
) {
    companion object {
        fun from(
            projection: VerificationProjection,
            photo: PhotoResponse?,
            cheered: Boolean = false,
        ): VerificationResponse {
            return VerificationResponse(
                verificationId = projection.verificationId,
                content = projection.content,
                photo = photo,
                recordedAt = projection.recordedAt,
                verificationDate = projection.verificationDate,
                cheers = VerificationCheerCountResponse.listFrom(projection.cheers),
                cheered = cheered,
            )
        }
    }
}
