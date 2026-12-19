package proov.domain.home.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import proov.domain.home.dto.response.HomeResponse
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
        summary = "홈 조회 API",
        description = "회원 시간대의 오늘과 이번 주(월요일~일요일)를 기준으로 홈 화면에 필요한 값을 한 번에 반환합니다. 주간 평균 달성률과 캘린더는 이번 주에 기간이 걸치는 내 공약을, 공약 목록은 오늘이 기간 안인 내 공약을 대상으로 합니다. 종료된 모임과 나간 모임의 공약은 포함하지 않습니다.",
    )
    @GetMapping
    fun getHome(
        @AuthenticationPrincipal(expression = "subject") userId: String,
    ): ResponseEntity<ApiResponse<HomeResponse>> {
        return ApiResponse.ok(homeFacade.getHome(userId))
    }
}
