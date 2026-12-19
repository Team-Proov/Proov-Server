package proov.domain.home.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import proov.domain.home.dto.response.HomePromiseListResponse
import proov.domain.home.dto.response.HomeWeeklySummaryResponse
import proov.domain.home.facade.HomeFacade
import proov.global.common.response.ApiResponse

@Tag(
    name = "Home",
    description = "홈 API",
)
@RestController
@RequestMapping("/api/v1/home")
class HomeController(
    private val homeFacade: HomeFacade,
) {
    @Operation(
        summary = "홈 주간 요약 조회 API",
        description = "회원 시간대의 오늘 인증 수와 이번 주(월요일~일요일)의 평균 달성률, 캘린더를 반환합니다. 이번 주에 기간이 걸치는 내 공약이 대상이며 종료된 모임과 나간 모임의 공약은 포함하지 않습니다.",
    )
    @GetMapping("/weekly-summary")
    fun getWeeklySummary(
        @AuthenticationPrincipal(expression = "subject") userId: String,
    ): ResponseEntity<ApiResponse<HomeWeeklySummaryResponse>> {
        return ApiResponse.ok(homeFacade.getWeeklySummary(userId))
    }

    @Operation(
        summary = "홈 내 공약 목록 조회 API",
        description = "회원 시간대의 오늘이 기간 안인 내 공약을 오늘 인증 수, 달성률과 함께 반환합니다. 종료된 모임과 나간 모임의 공약은 포함하지 않습니다.",
    )
    @GetMapping("/promises")
    fun getTodayPromises(
        @AuthenticationPrincipal(expression = "subject") userId: String,
    ): ResponseEntity<ApiResponse<HomePromiseListResponse>> {
        return ApiResponse.ok(homeFacade.getTodayPromises(userId))
    }
}
