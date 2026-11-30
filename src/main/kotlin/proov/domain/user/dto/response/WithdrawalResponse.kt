package proov.domain.user.dto.response

import com.fasterxml.jackson.annotation.JsonInclude
import io.swagger.v3.oas.annotations.media.Schema

@JsonInclude(JsonInclude.Include.NON_NULL)
@ConsistentCopyVisibility
data class WithdrawalResponse private constructor(
    @field:Schema(
        description = "계정 삭제는 완료됨. PENDING은 외부 연결 해제 재시도 중",
        allowableValues = ["COMPLETED", "PENDING", "MANUAL_REQUIRED", "NOT_REQUIRED"],
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    val revocationStatus: String,
    @field:Schema(description = "이전 Apple 자격증명이 없을 때 앱에서 안내할 수동 권한 취소 주소", nullable = true)
    val revocationUrl: String?,
) {
    companion object {
        fun of(
            revocationStatus: String,
        ): WithdrawalResponse {
            return WithdrawalResponse(revocationStatus, if (revocationStatus == "MANUAL_REQUIRED") "https://support.apple.com/102571" else null)
        }
    }
}
