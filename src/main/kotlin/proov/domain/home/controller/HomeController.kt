package proov.domain.home.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import proov.domain.home.dto.request.GetHomeTodayPromisesRequest
import proov.domain.home.dto.request.HomePeriodRequest
import proov.domain.home.dto.response.HomeAverageAchievementResponse
import proov.domain.home.dto.response.HomeCalendarResponse
import proov.domain.home.dto.response.HomeTodayPromiseListResponse
import proov.domain.home.dto.response.HomeTodayVerificationResponse
import proov.domain.home.dto.response.OnboardingResponse
import proov.domain.home.facade.HomeFacade
import proov.global.common.response.ApiResponse

@Tag(
    name = "Home",
    description = "HOME API",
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
        summary = "홈 기간별 평균 달성률 조회 API",
        description = "시작일부터 종료일까지 내 공약의 평균 달성률을 반환합니다. 하루 목표 횟수까지 인정한 뒤 매주 인증 수가 가장 많은 목표 일수만큼만 반영합니다. 주 3일 하루 2회 목표에 6일간 한 번씩 인증하면 그 주의 달성률은 50%입니다. 이번 주 달성률은 그 주의 월요일과 일요일을 보냅니다. 기간은 양 끝 날짜를 포함해 최대 31일이며, 넘거나 종료일이 시작일보다 빠르면 400입니다. 종료된 모임과 나간 모임의 공약은 포함하지 않습니다.",
    )
    @GetMapping("/average-achievements")
    fun getAverageAchievement(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @Valid request: HomePeriodRequest,
    ): ResponseEntity<ApiResponse<HomeAverageAchievementResponse>> {
        val homePeriodCommand = request.toCommand()

        return ApiResponse.ok(homeFacade.getAverageAchievement(userId, homePeriodCommand))
    }

    @Operation(
        summary = "홈 오늘의 내 공약 목록 조회 API",
        description = "회원 시간대에서 오늘 진행하는 공약을 최근 생성 순으로 반환합니다. status를 생략하면 전체, PENDING은 인증 전, COMPLETED는 완료입니다. 오늘 목표 횟수 또는 이번 주 목표 일수를 채우면 완료입니다. 개수는 필터와 관계없이 각 탭의 전체 건수입니다.",
    )
    @GetMapping("/today-promises")
    fun getTodayPromises(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @Valid request: GetHomeTodayPromisesRequest,
    ): ResponseEntity<ApiResponse<HomeTodayPromiseListResponse>> {
        val getHomeTodayPromisesCommand = request.toCommand()

        return ApiResponse.ok(homeFacade.getTodayPromises(userId, getHomeTodayPromisesCommand))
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

    @Operation(
        summary = "홈 캘린더 조회 API",
        description = "시작일부터 종료일까지 날짜별 달성률을 반환합니다. 그날 공약들의 하루 목표 대비 달성률을 평균 내며, 하루 목표를 넘긴 인증은 넣지 않습니다. 주 n일 공약은 인증한 날에만 평균에 넣습니다. 주간 캘린더는 그 주의 월요일과 일요일을 보냅니다. 기간은 양 끝 날짜를 포함해 최대 31일이며, 넘거나 종료일이 시작일보다 빠르면 400입니다. 종료된 모임의 공약은 회원 시간대의 종료일 전날까지만 넣고, 나간 모임의 공약은 포함하지 않습니다. joinedDate는 회원의 가입일이며, 과거로 이동할 수 있는 범위를 정할 때 사용합니다.",
    )
    @GetMapping("/calendar")
    fun getCalendar(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @Valid request: HomePeriodRequest,
    ): ResponseEntity<ApiResponse<HomeCalendarResponse>> {
        val homePeriodCommand = request.toCommand()

        return ApiResponse.ok(homeFacade.getCalendar(userId, homePeriodCommand))
    }
}
