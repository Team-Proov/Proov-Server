package proov.domain.verification.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import proov.domain.verification.dto.request.CreateVerificationRequest
import proov.domain.verification.dto.response.VerificationCountResponse
import proov.domain.verification.dto.response.VerificationCreatedResponse
import proov.domain.verification.facade.VerificationFacade
import proov.global.common.response.ApiResponse

@Tag(name = "Verification", description = "인증 API")
@RestController
@RequestMapping("/api/v1/promises/{promiseId}/verifications")
class VerificationController(
    private val verificationFacade: VerificationFacade,
) {
    @Operation(
        summary = "공약 인증 등록 API",
        description = "내 공약에서 선택한 인증 방식에 맞춰 글은 content로, 업로드 완료 확인을 마친 사진은 photoId로 보내 인증을 남깁니다. 선택한 방식과 다르게 보내면 400 VERIFICATION_METHOD_MISMATCH로 응답합니다.공약 기간은 회원 시간대의 오늘 날짜로 확인하고, 기간 밖이면 409 VERIFICATION_OUTSIDE_PROMISE_PERIOD로 응답합니다. 같은 날 여러 번 인증할 수 있으며 첫 인증이면 온보딩을 완료합니다. 완료 화면에 표시할 오늘 인증 수와 하루 목표, 등록 직전과 직후의 달성률을 함께 반환합니다.",
    )
    @PostMapping
    fun createVerification(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable promiseId: String,
        @Valid @RequestBody request: CreateVerificationRequest,
    ): ResponseEntity<ApiResponse<VerificationCreatedResponse>> {
        val createVerificationCommand = request.toCommand(promiseId)

        return ApiResponse.created(verificationFacade.createVerification(userId, createVerificationCommand))
    }

    @Operation(summary = "공약 인증 수 조회 API")
    @GetMapping("/count")
    fun getVerificationCount(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable promiseId: String,
    ): ResponseEntity<ApiResponse<VerificationCountResponse>> {
        return ApiResponse.ok(verificationFacade.getVerificationCount(userId, promiseId))
    }
}
