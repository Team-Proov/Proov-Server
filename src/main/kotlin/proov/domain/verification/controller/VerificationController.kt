package proov.domain.verification.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import proov.domain.verification.dto.request.CreateVerificationRequest
import proov.domain.verification.dto.response.VerificationCreatedResponse
import proov.domain.verification.dto.response.VerificationPageResponse
import proov.domain.verification.service.VerificationService
import proov.global.auth.jwt.components.requireUserId
import proov.global.common.response.ApiResponse
import proov.global.common.validation.TsidFormat

@Tag(
    name = "Verification",
    description = "실천 인증",
)
@RestController
@RequestMapping("/api/v1")
class VerificationController(private val verificationService: VerificationService) {
    @Operation(summary = "실천 인증 등록 API")
    @PostMapping("/promises/{promiseId}/verifications")
    fun createVerification(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable @Pattern(regexp = TsidFormat.PATTERN) promiseId: String,
        @RequestBody @Valid request: CreateVerificationRequest,
    ): ResponseEntity<ApiResponse<VerificationCreatedResponse>> {
        return ApiResponse.created(
            verificationService.createVerification(
                jwt.requireUserId(),
                promiseId,
                request.content,
            ),
        )
    }

    @Operation(summary = "공약별 인증 기록 조회 API")
    @GetMapping("/promises/{promiseId}/verifications")
    fun getPromiseVerifications(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable @Pattern(regexp = TsidFormat.PATTERN) promiseId: String,
        @RequestParam(required = false) @Size(max = 64) cursor: String?,
        @RequestParam(defaultValue = "20") @Min(1) @Max(100) size: Int,
    ): ResponseEntity<ApiResponse<VerificationPageResponse>> {
        return ApiResponse.ok(
            verificationService.getPromiseRecords(
                jwt.requireUserId(),
                promiseId,
                cursor,
                size,
            ),
        )
    }

    @Operation(summary = "내 인증 기록 조회 API")
    @GetMapping("/users/me/verifications")
    fun getMyVerifications(
        @AuthenticationPrincipal jwt: Jwt,
        @RequestParam(required = false) @Size(max = 64) cursor: String?,
        @RequestParam(defaultValue = "20") @Min(1) @Max(100) size: Int,
    ): ResponseEntity<ApiResponse<VerificationPageResponse>> {
        return ApiResponse.ok(
            verificationService.getMyRecords(
                jwt.requireUserId(),
                cursor,
                size,
            ),
        )
    }
}
