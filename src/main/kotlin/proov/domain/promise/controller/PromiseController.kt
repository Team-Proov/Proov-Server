package proov.domain.promise.controller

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
import proov.domain.promise.dto.response.PromiseDetailResponse
import proov.domain.promise.dto.response.PromiseSavedResponse
import proov.domain.promise.facade.PromiseFacade
import proov.global.common.response.ApiResponse

@Tag(name = "Promise", description = "공약 API")
@RestController
@RequestMapping("/api/v1/promises")
class PromiseController(
    private val promiseFacade: PromiseFacade,
) {
    @Operation(summary = "공약 생성 API")
    @PostMapping
    fun createPromise(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @Valid @RequestBody request: CreatePromiseRequest,
    ): ResponseEntity<ApiResponse<PromiseSavedResponse>> {
        val createPromiseCommand = request.toCommand()

        return ApiResponse.created(promiseFacade.createPromise(userId, createPromiseCommand))
    }

    @Operation(summary = "공약 수정 API")
    @PutMapping("/{promiseId}")
    fun updatePromise(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable promiseId: String,
        @Valid @RequestBody request: UpdatePromiseRequest,
    ): ResponseEntity<ApiResponse<PromiseSavedResponse>> {
        val updatePromiseCommand = request.toCommand(promiseId)

        return ApiResponse.ok(promiseFacade.updatePromise(userId, updatePromiseCommand))
    }

    @Operation(summary = "공약 삭제 API")
    @DeleteMapping("/{promiseId}")
    fun deletePromise(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable promiseId: String,
    ): ResponseEntity<ApiResponse<Unit>> {
        promiseFacade.deletePromise(userId, promiseId)

        return ApiResponse.ok()
    }

    @Operation(summary = "공약 상세 조회 API")
    @GetMapping("/{promiseId}")
    fun getPromiseDetail(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable promiseId: String,
    ): ResponseEntity<ApiResponse<PromiseDetailResponse>> {
        return ApiResponse.ok(promiseFacade.getPromiseDetail(userId, promiseId))
    }
}
