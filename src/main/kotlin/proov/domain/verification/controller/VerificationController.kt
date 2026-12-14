package proov.domain.verification.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import proov.domain.verification.dto.response.VerificationCountResponse
import proov.domain.verification.facade.VerificationFacade
import proov.global.common.response.ApiResponse

@Tag(
    name = "Verification",
    description = "인증 API",
)
@RestController
@RequestMapping("/api/v1/promises/{promiseId}/verifications")
class VerificationController(
    private val verificationFacade: VerificationFacade,
) {
    @Operation(summary = "공약 인증 수 조회 API")
    @GetMapping("/count")
    fun getVerificationCount(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable promiseId: String,
    ): ResponseEntity<ApiResponse<VerificationCountResponse>> {
        return ApiResponse.ok(verificationFacade.getVerificationCount(userId, promiseId))
    }
}
