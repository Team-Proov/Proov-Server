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
import proov.domain.verification.dto.request.GetMyVerificationsRequest
import proov.domain.verification.dto.request.GetPromiseVerificationsRequest
import proov.domain.verification.dto.response.MyVerificationListResponse
import proov.domain.verification.dto.response.PromiseVerificationListResponse
import proov.domain.verification.dto.response.VerificationCreatedResponse
import proov.domain.verification.dto.response.VerificationStreakResponse
import proov.domain.verification.dto.response.VerificationDetailResponse
import proov.domain.verification.facade.VerificationFacade
import proov.global.common.response.ApiResponse

// 공약에 딸린 인증 API와 내 인증 기록 API를 함께 둔다. 두 경로의 앞부분이 달라 공통 경로는 /api/v1까지만 묶는다.
@Tag(
    name = "Verification",
    description = "공약 인증 API",
)
@RestController
@RequestMapping("/api/v1")
class VerificationController(
    private val verificationFacade: VerificationFacade,
) {
    @Operation(
        summary = "공약 인증 등록 API",
        description = "내 공약에 글 인증을 남깁니다. 인증 방식으로 글만 고른 공약에만 등록할 수 있고, 아니면 400 VERIFICATION_METHOD_MISMATCH로 응답합니다. 공약 기간은 회원 시간대의 오늘 날짜로 확인하고, 기간 밖이면 409 VERIFICATION_OUTSIDE_PROMISE_PERIOD로 응답합니다. 같은 날 여러 번 인증할 수 있으며 첫 인증이면 온보딩을 완료합니다. 오늘 인증 수에는 초과 인증도 포함합니다. 등록 전후의 공약 달성률은 하루 목표와 주간 목표 일수까지만 인정해 전체 기간 기준으로 계산합니다.",
    )
    @PostMapping("/promises/{promiseId}/verifications")
    fun createVerification(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable promiseId: String,
        @Valid @RequestBody request: CreateVerificationRequest,
    ): ResponseEntity<ApiResponse<VerificationCreatedResponse>> {
        val createVerificationCommand = request.toCommand(promiseId)

        return ApiResponse.created(verificationFacade.createVerification(userId, createVerificationCommand))
    }

    @Operation(
        summary = "공약 인증 내역 조회 API",
        description = "같은 모임의 현재 참여자가 공약의 인증을 최근에 남긴 순서로 조회합니다. 공약 작성자의 닉네임과 내 인증 여부, 삭제되지 않은 전체 인증 수를 함께 반환합니다. 각 인증에는 받은 응원의 유형별 건수가 포함됩니다. nextCursor는 이 페이지 마지막 인증의 ID이며, 다음 페이지는 그 값을 cursor로 보내 요청합니다.",
    )
    @GetMapping("/promises/{promiseId}/verifications")
    fun getPromiseVerifications(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable promiseId: String,
        @Valid request: GetPromiseVerificationsRequest,
    ): ResponseEntity<ApiResponse<PromiseVerificationListResponse>> {
        val getPromiseVerificationsCommand = request.toCommand(promiseId)

        return ApiResponse.ok(verificationFacade.getPromiseVerifications(userId, getPromiseVerificationsCommand))
    }

    @Operation(
        summary = "나의 인증 기록 조회 API",
        description = "내가 인증을 남긴 공약을 최근에 인증한 순서로 묶어 조회합니다. 공약마다 전체 인증 수와 recordSize(1~20, 기본 20)만큼의 최신 인증을 반환합니다. 다음 공약 묶음은 nextCursor로, 공약별 다음 인증은 nextRecordsCursor를 공약 인증 내역 조회 API의 cursor로 보내 이어 읽습니다.",
    )
    @GetMapping("/users/me/verifications")
    fun getMyVerifications(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @Valid request: GetMyVerificationsRequest,
    ): ResponseEntity<ApiResponse<MyVerificationListResponse>> {
        val getMyVerificationsCommand = request.toCommand()

        return ApiResponse.ok(verificationFacade.getMyVerifications(userId, getMyVerificationsCommand))
    }

    @Operation(
        summary = "내 연속 인증 일수 조회 API",
        description = "마이페이지의 현재 연속 인증 일수(currentStreakDays)와 최고 기록(longestStreakDays)을 조회합니다. 현재 참여 중인 모임(종료된 모임 포함)에 남아 있는 내 모든 공약의 인증을 합쳐 세고, 같은 날 여러 번 인증해도 하루로 셉니다. 인증 날짜는 인증할 때의 날짜를 쓰고 오늘은 회원 시간대(없으면 한국 시간)로 정합니다. 오늘 아직 인증하지 않았으면 어제까지 이어진 일수를 현재 연속 일수로 반환하고, 어제와 오늘 모두 인증이 없으면 0입니다.",
    )
    @GetMapping("/users/me/verification-streak")
    fun getVerificationStreak(
        @AuthenticationPrincipal(expression = "subject") userId: String,
    ): ResponseEntity<ApiResponse<VerificationStreakResponse>> {
        return ApiResponse.ok(verificationFacade.getVerificationStreak(userId))
    }

    @Operation(
        summary = "인증 상세 조회 API",
        description = "같은 모임의 현재 참여자가 인증 한 건을 조회합니다. 인증 내용과 공약, 모임, 작성자, 받은 응원의 유형별 건수를 반환하며 isMine으로 내 인증인지 구분합니다.",
    )
    @GetMapping("/verifications/{verificationId}")
    fun getVerificationDetail(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable verificationId: String,
    ): ResponseEntity<ApiResponse<VerificationDetailResponse>> {
        return ApiResponse.ok(verificationFacade.getVerificationDetail(userId, verificationId))
    }
}
