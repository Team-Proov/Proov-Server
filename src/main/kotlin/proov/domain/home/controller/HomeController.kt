package proov.domain.home.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import proov.domain.home.dto.response.OnboardingResponse
import proov.domain.home.dto.response.HomeTodayVerificationResponse
import proov.domain.home.dto.response.HomeWeeklyAchievementResponse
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
        description = "회원 시간대의 오늘 날짜와 오늘 한 번 이상 인증한 공약 수를 반환합니다. 종료된 모임과 나간 모임의 공약은 포함하지 않습니다.",
    )
    @GetMapping("/today-verification")
    fun getTodayVerification(
        @AuthenticationPrincipal(expression = "subject") userId: String,
    ): ResponseEntity<ApiResponse<HomeTodayVerificationResponse>> {
        return ApiResponse.ok(homeFacade.getTodayVerification(userId))
    }

    @Operation(
        summary = "홈 주간 달성률 조회 API",
        description = "회원 시간대의 이번 주(월요일~일요일) 날짜와 그 주에 기간이 걸치는 내 공약들의 평균 달성률을 반환합니다. 각 달성률은 누적 인증으로 계산하되 하루는 하루 목표 횟수까지, 한 주(월~일)는 그 주 목표까지만 세며 종료된 모임과 나간 모임의 공약은 포함하지 않습니다.",
    )
    @GetMapping("/weekly-achievement")
    fun getWeeklyAchievement(
        @AuthenticationPrincipal(expression = "subject") userId: String,
    ): ResponseEntity<ApiResponse<HomeWeeklyAchievementResponse>> {
        return ApiResponse.ok(homeFacade.getWeeklyAchievement(userId))
    }

    @Operation(
        summary = "홈 온보딩 상태 조회 API",
        description = "모임 참여, 공약 만들기, 첫 인증 가운데 이어서 할 단계를 반환합니다. 온보딩을 마친 회원은 모임을 나가도 다시 안내하지 않습니다.",
    )
    @GetMapping("/onboarding")
    fun getOnboarding(
        @AuthenticationPrincipal(expression = "subject") userId: String,
    ): ResponseEntity<ApiResponse<OnboardingResponse>> {
        return ApiResponse.ok(homeFacade.getOnboarding(userId))
    }
}
