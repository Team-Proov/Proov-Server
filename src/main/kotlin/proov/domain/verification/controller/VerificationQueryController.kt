package proov.domain.verification.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import proov.domain.verification.dto.request.GetMyVerificationsRequest
import proov.domain.verification.dto.request.GetVerificationsRequest
import proov.domain.verification.dto.response.MyVerificationPageResponse
import proov.domain.verification.dto.response.VerificationDetailResponse
import proov.domain.verification.dto.response.VerificationPageResponse
import proov.domain.verification.facade.VerificationFacade
import proov.global.common.response.ApiResponse

@Tag(
    name = "Verification",
    description = "인증 API",
)
@RestController
class VerificationQueryController(
    private val verificationFacade: VerificationFacade,
) {
    @Operation(
        summary = "공약 인증 내역 조회 API",
        description = "같은 모임의 현재 참여자가 공약의 인증을 최근에 남긴 순서로 조회합니다. 인증마다 받은 응원의 유형별 건수를 함께 반환합니다. 다음 페이지는 응답의 nextCursor를 cursor로 보내 요청합니다.",
    )
    @GetMapping("/api/v1/promises/{promiseId}/verifications")
    fun getPromiseVerifications(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable promiseId: String,
        @Valid request: GetVerificationsRequest,
    ): ResponseEntity<ApiResponse<VerificationPageResponse>> {
        val getVerificationsCommand = request.toCommand()

        return ApiResponse.ok(verificationFacade.getPromiseVerifications(userId, promiseId, getVerificationsCommand))
    }

    @Operation(
        summary = "나의 인증 기록 조회 API",
        description = "내가 인증을 남긴 공약을 최근에 인증한 순서로 묶어 조회합니다. 공약마다 전체 인증 수와 recordSize(1~20, 기본 20)만큼의 최신 인증을 반환합니다. 다음 공약 묶음은 nextCursor로, 공약별 다음 인증은 nextRecordsCursor를 공약 인증 내역 조회 API의 cursor로 보내 이어 읽습니다.",
    )
    @GetMapping("/api/v1/users/me/verifications")
    fun getMyVerifications(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @Valid request: GetMyVerificationsRequest,
    ): ResponseEntity<ApiResponse<MyVerificationPageResponse>> {
        val getMyVerificationsCommand = request.toCommand()

        return ApiResponse.ok(verificationFacade.getMyVerifications(userId, getMyVerificationsCommand))
    }

    @Operation(
        summary = "인증 상세 조회 API",
        description = "같은 모임의 현재 참여자가 인증 한 건을 조회합니다. 인증 내용과 공약, 모임, 작성자, 받은 응원의 유형별 건수를 반환하며 isMine으로 내 인증인지 구분합니다.",
    )
    @GetMapping("/api/v1/verifications/{verificationId}")
    fun getVerificationDetail(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable verificationId: String,
    ): ResponseEntity<ApiResponse<VerificationDetailResponse>> {
        return ApiResponse.ok(verificationFacade.getVerificationDetail(userId, verificationId))
    }
}
