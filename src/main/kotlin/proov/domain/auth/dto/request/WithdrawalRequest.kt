package proov.domain.auth.dto.request

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import proov.domain.auth.dto.command.WithdrawalCommand
import proov.domain.user.enums.WithdrawalReason
import proov.global.common.extension.ofIgnoreCase
import proov.global.common.validation.ValidEnum
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

data class WithdrawalRequest(
    @field:NotBlank
    @field:ValidEnum(WithdrawalReason::class)
    val reason: String,

    // 길이는 정리한 뒤 코드 포인트로 다시 센다. 여기서는 지나치게 긴 원문만 먼저 거절한다.
    @field:Schema(description = "기타(OTHER)를 고른 경우에만 보내는 15~300자의 탈퇴 이유")
    @field:Size(max = WithdrawalReason.MAX_DETAIL_LENGTH * 2)
    val detail: String? = null,

    @field:Schema(description = "탈퇴 안내를 모두 확인했다는 체크 여부. true여야 탈퇴할 수 있음")
    val confirmed: Boolean,
) {
    fun toCommand(): WithdrawalCommand {
        // 안내 확인은 형식 오류와 구분되는 전용 코드로 알려, 앱이 체크를 요청하는 화면으로 안내할 수 있게 한다.
        if (!confirmed) {
            throw CustomException(ErrorCode.WITHDRAWAL_CONFIRMATION_REQUIRED)
        }

        val withdrawalReason = ofIgnoreCase<WithdrawalReason>(reason)
        val normalizedDetail = withdrawalReason.normalizeDetail(detail)

        return WithdrawalCommand.of(withdrawalReason, normalizedDetail)
    }
}
