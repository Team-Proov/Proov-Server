package proov.domain.auth.dto.response

import com.fasterxml.jackson.annotation.JsonInclude
import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.auth.enums.RevocationStatus

@Schema(description = "회원탈퇴 결과. 탈퇴는 완료됐고 소셜 계정의 연결 해제 상태만 구분함")
@JsonInclude(JsonInclude.Include.NON_NULL)
class WithdrawalResponse private constructor(
    @field:Schema(
        description = "COMPLETED 해제 완료, PENDING 해제 미완료(재시도 스케줄러가 실행되는 서버에서만 자동 재시도), " +
            "MANUAL_REQUIRED 회원이 직접 해제 필요, NOT_REQUIRED 해제할 연결 없음",
    )
    val revocationStatus: RevocationStatus,

    @field:Schema(description = "MANUAL_REQUIRED일 때 회원이 직접 연결을 해제하는 방법을 안내하는 주소")
    val revocationUrl: String?,
) {
    companion object {
        fun of(
            revocationStatus: RevocationStatus,
            revocationUrl: String?,
        ): WithdrawalResponse {
            return WithdrawalResponse(revocationStatus, revocationUrl)
        }
    }
}
