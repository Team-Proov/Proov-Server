package proov.domain.home.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import proov.domain.home.dto.response.HomeTodayVerificationResponse
import proov.domain.home.dto.response.OnboardingResponse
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
        summary = "홈 오늘 인증 현황 조회 API",
        description = "회원 시간대의 오늘 날짜와 오늘 하루 목표 횟수를 모두 채운 공약 수를 반환합니다. 하루 세 번이 목표면 세 번을 모두 인증해야 한 개로 셉니다. 종료된 모임과 나간 모임의 공약은 포함하지 않습니다.",
    )
    @GetMapping("/today-verification")
    fun getTodayVerification(
        @AuthenticationPrincipal(expression = "subject") userId: String,
    ): ResponseEntity<ApiResponse<HomeTodayVerificationResponse>> {
        return ApiResponse.ok(homeFacade.getTodayVerification(userId))
    }

    @Operation(
        summary = "홈 온보딩 상태 조회 API",
        description = "모임 참여, 공약 만들기, 첫 인증 가운데 이어서 할 단계를 반환합니다. 한 번 마친 단계는 모임을 나가거나 공약이 끝나거나 공약을 삭제해도 다시 안내하지 않습니다. 첫 인증까지 마친 회원의 다음 단계는 null입니다.",
    )
    @GetMapping("/onboarding")
    fun getOnboarding(
        @AuthenticationPrincipal(expression = "subject") userId: String,
    ): ResponseEntity<ApiResponse<OnboardingResponse>> {
        return ApiResponse.ok(homeFacade.getOnboarding(userId))
    }
}
