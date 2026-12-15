package proov.domain.verification.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.verification.dto.VerificationCursor

class MyVerificationPageResponse private constructor(
    @field:Schema(description = "인증이 한 건 이상인 내 공약별 묶음. 최근에 인증한 공약부터 정렬")
    val promises: List<PromiseVerificationsResponse>,

    @field:Schema(description = "다음 공약 묶음을 요청할 때 cursor로 그대로 보내는 값. 더 읽을 공약이 없으면 null")
    val nextCursor: String?,
) {
    companion object {
        fun of(
            promises: List<PromiseVerificationsResponse>,
            nextCursor: VerificationCursor?,
        ): MyVerificationPageResponse {
            return MyVerificationPageResponse(
                promises = promises,
                nextCursor = nextCursor?.encode(),
            )
        }
    }
}
