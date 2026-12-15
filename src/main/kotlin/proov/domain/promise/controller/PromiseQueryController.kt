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

@Tag(
    name = "Promise",
    description = "공약 API",
)
@RestController
@RequestMapping("/api/v1/promises")
class PromiseQueryController(
    private val promiseQueryFacade: PromiseQueryFacade,
) {
    @Operation(
        summary = "공약 상세 조회 API",
        description = "같은 모임의 현재 참여자가 공약의 최신 설정과 작성자, 남은 수정 횟수를 조회합니다. 누적 인증 수와 목표 인증 수, 달성률, 작성자 시간대 날짜로 센 현재 연속 인증 일수를 함께 반환합니다.",
    )
    @GetMapping("/{promiseId}")
    fun getPromiseDetail(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable promiseId: String,
    ): ResponseEntity<ApiResponse<PromiseDetailResponse>> {
        return ApiResponse.ok(promiseQueryFacade.getPromiseDetail(userId, promiseId))
    }
}
