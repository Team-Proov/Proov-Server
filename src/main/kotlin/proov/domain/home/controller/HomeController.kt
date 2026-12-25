package proov.domain.home.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import proov.domain.home.dto.command.HomePeriodCommand
import proov.domain.home.dto.response.HomePeriodAchievementResponse
import proov.domain.home.dto.response.HomePromiseListResponse
import proov.domain.home.dto.response.HomeTodayVerificationResponse
import proov.domain.home.facade.HomeFacade
import proov.global.common.response.ApiResponse
import java.time.LocalDate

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
        summary = "홈 기간별 달성 현황 조회 API",
        description = "시작일부터 종료일까지 내 공약의 평균 달성률과 날짜별 전체, 인증 전, 완료 공약 수를 반환합니다. 달성률은 조회 기간의 목표 대비 조회 기간의 인증으로 계산합니다. 주 3회 공약처럼 그 주의 목표를 이미 채운 공약은 남은 날의 수에 넣지 않습니다. 한 주를 조회하려면 그 주의 월요일과 일요일을 보냅니다. 기간은 양 끝 날짜를 포함해 최대 31일이며, 넘거나 종료일이 시작일보다 빠르면 400입니다. 종료된 모임과 나간 모임의 공약은 포함하지 않습니다.",
    )
    @GetMapping("/achievements")
    fun getPeriodAchievement(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) startDate: LocalDate,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) endDate: LocalDate,
    ): ResponseEntity<ApiResponse<HomePeriodAchievementResponse>> {
        val homePeriodCommand = HomePeriodCommand.of(startDate, endDate)

        return ApiResponse.ok(homeFacade.getPeriodAchievement(userId, homePeriodCommand))
    }

    @Operation(
        summary = "홈 내 공약 목록 조회 API",
        description = "시작일부터 종료일까지 인증해야 하거나 인증을 마친 내 공약 전체를 최근에 만든 순서로 반환합니다. 캘린더에서 고른 하루를 보려면 그 날짜를 시작일과 종료일에 똑같이 보냅니다. 주 3회 공약처럼 그 주의 목표를 이미 채운 공약은 남은 날의 목록에 넣지 않습니다. 카드마다 조회 기간의 인증 수와 목표 수, 완료 여부를 함께 내려 앱이 전체, 인증 전, 완료 탭을 나눕니다. 기간은 양 끝 날짜를 포함해 최대 31일이며, 넘거나 종료일이 시작일보다 빠르면 400입니다. 종료된 모임과 나간 모임의 공약은 포함하지 않습니다.",
    )
    @GetMapping("/promises")
    fun getPromises(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) startDate: LocalDate,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) endDate: LocalDate,
    ): ResponseEntity<ApiResponse<HomePromiseListResponse>> {
        val homePeriodCommand = HomePeriodCommand.of(startDate, endDate)

        return ApiResponse.ok(homeFacade.getPromises(userId, homePeriodCommand))
    }
}
