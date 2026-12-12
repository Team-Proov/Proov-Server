package proov.domain.promise.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import proov.domain.promise.dto.response.PromiseDetailResponse
import proov.domain.promise.facade.PromiseQueryFacade
import proov.global.common.response.ApiResponse

@Tag(name = "Promise", description = "공약 API")
@RestController
@RequestMapping("/api/v1/promises")
class PromiseQueryController(
    private val promiseQueryFacade: PromiseQueryFacade,
) {
    @Operation(summary = "공약 상세 조회 API")
    @GetMapping("/{promiseId}")
    fun getPromiseDetail(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable promiseId: String,
    ): ResponseEntity<ApiResponse<PromiseDetailResponse>> {
        return ApiResponse.ok(promiseQueryFacade.getPromiseDetail(userId, promiseId))
    }
}
