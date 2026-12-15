package proov.domain.verification.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.verification.dto.VerificationCursor

class VerificationPageResponse private constructor(
    @field:Schema(description = "최근에 남긴 인증부터 정렬한 한 페이지")
    val records: List<VerificationRecordResponse>,

    @field:Schema(description = "다음 페이지를 요청할 때 cursor로 그대로 보내는 값. 더 읽을 인증이 없으면 null")
    val nextCursor: String?,
) {
    companion object {
        fun of(
            records: List<VerificationRecordResponse>,
            nextCursor: VerificationCursor?,
        ): VerificationPageResponse {
            return VerificationPageResponse(
                records = records,
                nextCursor = nextCursor?.encode(),
            )
        }
    }
}
