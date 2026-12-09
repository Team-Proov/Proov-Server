package proov.domain.auth.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import proov.domain.auth.dto.request.WithdrawalRequest
import proov.domain.auth.dto.response.WithdrawalResponse
import proov.domain.auth.facade.WithdrawalFacade
import proov.global.auth.jwt.components.requireUserId
import proov.global.common.response.ApiResponse

@Tag(
    name = "Auth",
    description = "인증 API",
)
@RestController
class WithdrawalController(
    private val withdrawalFacade: WithdrawalFacade,
) {
    @Operation(
        summary = "회원탈퇴 API",
        description = "회원탈퇴와 모든 기기의 세션 폐기를 먼저 완료합니다. 응답의 revocationStatus는 소셜 계정 연결 해제 상태입니다.",
    )
    @PostMapping("/api/v1/auth/withdrawal")
    fun withdraw(
        @AuthenticationPrincipal jwt: Jwt,
        @Valid @RequestBody request: WithdrawalRequest,
    ): ResponseEntity<ApiResponse<WithdrawalResponse>> {
        return ApiResponse.ok(
            withdrawalFacade.withdraw(
                jwt.requireUserId(),
                request.toCommand(),
            ),
        )
    }
}
