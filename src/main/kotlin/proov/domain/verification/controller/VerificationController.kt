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
import proov.domain.verification.dto.response.GroupedVerificationPageResponse
import proov.domain.verification.dto.response.VerificationCreatedResponse
import proov.domain.verification.dto.response.VerificationDetailResponse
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
    @Operation(
        summary = "실천 인증 등록 API",
        description = "내 공약에서 선택한 인증 방식을 모두 제출합니다. 텍스트는 content, 촬영 후 업로드를 완료한 사진 한 장은 photoId로 보냅니다. 오늘의 인증 수와 목표, 등록 직전과 직후의 달성률을 반환합니다.",
    )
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
                request.photoId,
            ),
        )
    }

    @Operation(
        summary = "인증 상세 조회 API",
        description = "같은 모임의 인증 한 건을 조회합니다. 작성자와 인증 내용, 사진, 받은 응원 횟수와 내가 이 인증에 마지막으로 보낸 응원의 종류 및 시각을 반환합니다.",
    )
    @GetMapping("/verifications/{verificationId}")
    fun getVerification(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable @Pattern(regexp = TsidFormat.PATTERN) verificationId: String,
    ): ResponseEntity<ApiResponse<VerificationDetailResponse>> {
        val userId = jwt.requireUserId()

        return ApiResponse.ok(verificationService.getVerification(userId, verificationId))
    }

    @Operation(
        summary = "공약별 인증 기록 조회 API",
        description = "같은 모임의 공약에 등록된 인증을 최신순으로 조회합니다. 사진 인증은 임시 조회 URL을 포함하며 다음 페이지는 nextCursor로 요청합니다.",
    )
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

    @Operation(
        summary = "공약별로 묶은 내 인증 기록 조회 API",
        description = "인증이 있는 내 공약을 최근 인증순으로 조회합니다. 공약마다 최신 인증 세 건과 사진, 응원을 반환합니다. " +
            "다음 공약은 nextCursor, 공약 안의 다음 인증은 공약별 인증 기록 API에 nextRecordsCursor를 보내 조회합니다.",
    )
    @GetMapping("/users/me/verifications/by-promise")
    fun getMyGroupedVerifications(
        @AuthenticationPrincipal jwt: Jwt,
        @RequestParam(required = false) @Size(max = 64) cursor: String?,
        @RequestParam(defaultValue = "20") @Min(1) @Max(100) size: Int,
    ): ResponseEntity<ApiResponse<GroupedVerificationPageResponse>> {
        return ApiResponse.ok(
            verificationService.getMyGroupedRecords(
                jwt.requireUserId(),
                cursor,
                size,
            ),
        )
    }

    @Operation(
        summary = "내 인증 기록 조회 API",
        description = "내 공약에 남긴 인증을 모임 전체에서 최신순으로 조회합니다. 기록에는 공약과 모임, 회원 현지 날짜 및 첨부한 사진의 임시 조회 URL이 포함됩니다.",
    )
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
