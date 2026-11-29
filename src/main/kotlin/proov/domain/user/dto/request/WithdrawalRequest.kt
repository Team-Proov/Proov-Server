package proov.domain.user.dto.request

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import proov.domain.user.enums.WithdrawalReason
import proov.global.common.validation.ValidEnum
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

data class WithdrawalRequest(
    @field:Schema(
        description = "잘 쓰지 않음 / 인증 번거로움 / 잦은 오류 / 기타. 대소문자 구분 없음",
        allowableValues = ["NOT_USING", "VERIFICATION_INCONVENIENT", "FREQUENT_ERRORS", "OTHER"],
        nullable = false,
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    @field:NotBlank
    @field:ValidEnum(WithdrawalReason::class)
    val reason: String?,
    @field:Schema(description = "OTHER일 때만 필수. 앞뒤 공백 제거 후 1~300자", nullable = true)
    @field:Size(max = 300)
    val detail: String?,
    @field:Schema(
        description = "탈퇴 안내 확인. true만 허용",
        allowableValues = ["true"],
        nullable = false,
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    @field:NotNull
    val confirmed: Boolean?,
) {
    fun validatedReason(): WithdrawalReason {
        if (confirmed != true) throw CustomException(ErrorCode.WITHDRAWAL_CONFIRMATION_REQUIRED)
        return WithdrawalReason.ofIgnoreCase(reason)
    }

    fun validatedDetail(
        withdrawalReason: WithdrawalReason,
    ): String? {
        val normalizedDetail = detail?.trim()?.takeIf { it.isNotEmpty() }
        if (withdrawalReason == WithdrawalReason.OTHER) {
            if (normalizedDetail == null || normalizedDetail.codePointCount(0, normalizedDetail.length) !in 1..300) {
                throw CustomException(ErrorCode.WITHDRAWAL_DETAIL_INVALID)
            }
            return normalizedDetail
        }
        // 선택하지 않은 자유 서술은 수집하지 않아 불필요한 개인정보 저장을 막는다.
        if (normalizedDetail != null) throw CustomException(ErrorCode.INVALID_INPUT)
        return null
    }
}
