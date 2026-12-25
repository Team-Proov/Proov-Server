package proov.domain.promise.controller

import proov.domain.promise.dto.response.PromiseDeletionPreviewResponse
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import proov.domain.promise.dto.request.CreatePromiseRequest
import proov.domain.promise.dto.request.UpdatePromiseRequest
import proov.domain.promise.dto.response.PromiseInfoResponse
import proov.domain.promise.dto.response.PromiseSummaryResponse
import proov.domain.promise.dto.response.FriendGroupPromiseListResponse
import proov.domain.promise.dto.response.MyGroupPromiseListResponse
import proov.domain.promise.dto.response.PromiseSavedResponse
import proov.domain.promise.facade.PromiseFacade
import proov.global.common.response.ApiResponse

@Tag(name = "Promise", description = "공약 API")
@RestController
@RequestMapping("/api/v1")
class PromiseController(
    private val promiseFacade: PromiseFacade,
) {
    @Operation(summary = "공약 생성 API")
    @PostMapping("/promises")
    fun createPromise(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @Valid @RequestBody request: CreatePromiseRequest,
    ): ResponseEntity<ApiResponse<PromiseSavedResponse>> {
        val createPromiseCommand = request.toCommand()

        return ApiResponse.created(promiseFacade.createPromise(userId, createPromiseCommand))
    }

    @Operation(summary = "공약 수정 API")
    @PutMapping("/promises/{promiseId}")
    fun updatePromise(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable promiseId: String,
        @Valid @RequestBody request: UpdatePromiseRequest,
    ): ResponseEntity<ApiResponse<PromiseSavedResponse>> {
        val updatePromiseCommand = request.toCommand(promiseId)

        return ApiResponse.ok(promiseFacade.updatePromise(userId, updatePromiseCommand))
    }

    @Operation(summary = "공약 삭제 API")
    @DeleteMapping("/promises/{promiseId}")
    fun deletePromise(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable promiseId: String,
    ): ResponseEntity<ApiResponse<Unit>> {
        promiseFacade.deletePromise(userId, promiseId)

        return ApiResponse.ok()
    }

    @Operation(
        summary = "공약 상세 요약 조회 API",
        description = "공약 상세 화면 위쪽 카드에 쓰는 공약과 모임 이름, 달성률, 인증한 횟수, 연속 인증 일수, 목표 인증 수, 종료일과 종료 여부를 반환합니다. 같은 모임의 현재 참여자만 조회할 수 있습니다. 인증 내역과 받은 응원 탭은 각 목록 API로 조회합니다.",
    )
    @GetMapping("/promises/{promiseId}/summary")
    fun getPromiseSummary(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable promiseId: String,
    ): ResponseEntity<ApiResponse<PromiseSummaryResponse>> {
        return ApiResponse.ok(promiseFacade.getPromiseSummary(userId, promiseId))
    }

    @Operation(
        summary = "공약 상세 정보 조회 API",
        description = "공약 상세 화면의 상세 정보 탭에 쓰는 이번 주 달성 일수, 인증 주기, 공약 기간, 인증 방식을 반환합니다. 작성자 본인만 조회할 수 있고 같은 모임의 다른 참여자는 403입니다.",
    )
    @GetMapping("/promises/{promiseId}/info")
    fun getPromiseInfo(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable promiseId: String,
    ): ResponseEntity<ApiResponse<PromiseInfoResponse>> {
        return ApiResponse.ok(promiseFacade.getPromiseInfo(userId, promiseId))
    }

    @Operation(
        summary = "모임의 친구 공약 목록 조회 API",
        description = "모임 화면의 친구의 공약 탭에 표시할 공약을 최신 생성순으로 반환합니다. cheeredToday는 조회한 회원의 오늘 직접 응원 여부입니다.",
    )
    @GetMapping("/groups/{groupId}/promises/friends")
    fun getFriendGroupPromises(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable groupId: String,
    ): ResponseEntity<ApiResponse<FriendGroupPromiseListResponse>> {
        return ApiResponse.ok(promiseFacade.getFriendGroupPromises(userId, groupId))
    }

    @Operation(
        summary = "공약 삭제 미리보기 API",
        description = "작성자가 삭제를 확인하기 전에 공약 제목과 함께 사라질 인증 수, 받은 응원 수를 반환합니다. 이 조회로 기록을 바꾸지 않습니다.",
    )
    @GetMapping("/promises/{promiseId}/deletion-preview")
    fun getDeletionPreview(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable promiseId: String,
    ): ResponseEntity<ApiResponse<PromiseDeletionPreviewResponse>> {
        return ApiResponse.ok(promiseFacade.getDeletionPreview(userId, promiseId))
    }

    @Operation(
        summary = "모임의 내 공약 목록 조회 API",
        description = "모임 화면의 나의 공약 탭에 표시할 공약을 최신 생성순으로 반환합니다. 종료된 모임도 조회할 수 있습니다.",
    )
    @GetMapping("/groups/{groupId}/promises/me")
    fun getMyGroupPromises(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable groupId: String,
    ): ResponseEntity<ApiResponse<MyGroupPromiseListResponse>> {
        return ApiResponse.ok(promiseFacade.getMyGroupPromises(userId, groupId))
    }
}
