package proov.domain.home.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import java.time.LocalDate
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import proov.domain.home.dto.response.HomePromiseListResponse
import proov.domain.home.dto.command.GetHomePeriodCommand
import proov.domain.home.dto.response.HomeCalendarResponse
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
        description = "회원 시간대의 오늘 한 번 이상 인증한 공약 수와 오늘 올린 인증 수를 반환합니다. 종료된 모임과 나간 모임의 공약은 포함하지 않습니다.",
    )
    @GetMapping("/today-verification")
    fun getTodayVerification(
        @AuthenticationPrincipal(expression = "subject") userId: String,
    ): ResponseEntity<ApiResponse<HomeTodayVerificationResponse>> {
        return ApiResponse.ok(homeFacade.getTodayVerification(userId))
    }

    @Operation(
        summary = "홈 주간 달성률 조회 API",
        description = "한 주(월요일~일요일)에 기간이 걸치는 내 공약들의 평균 달성률을 반환합니다. date를 생략하면 회원 시간대의 오늘이 속한 주이고, 보내면 그 날짜가 속한 주입니다. 달성률은 조회 시점의 누적 인증으로 계산하며 종료된 모임과 나간 모임의 공약은 포함하지 않습니다.",
    )
    @GetMapping("/weekly-achievement")
    fun getWeeklyAchievement(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) date: LocalDate?,
    ): ResponseEntity<ApiResponse<HomeWeeklyAchievementResponse>> {
        return ApiResponse.ok(homeFacade.getWeeklyAchievement(userId, date))
    }

    @Operation(
        summary = "홈 캘린더 조회 API",
        description = "시작일부터 종료일까지 날짜마다 그날 진행 중인 공약 수와 인증 전, 완료 수를 반환합니다. 기간은 시작일과 종료일을 포함해 최대 31일이며 넘거나 종료일이 시작일보다 빠르면 400입니다. 종료된 모임과 나간 모임의 공약은 포함하지 않습니다.",
    )
    @GetMapping("/calendar")
    fun getCalendar(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) startDate: LocalDate,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) endDate: LocalDate,
    ): ResponseEntity<ApiResponse<HomeCalendarResponse>> {
        val getHomePeriodCommand = GetHomePeriodCommand.of(startDate, endDate)

        return ApiResponse.ok(homeFacade.getCalendar(userId, getHomePeriodCommand))
    }

    @Operation(
        summary = "홈 내 공약 목록 조회 API",
        description = "시작일부터 종료일까지 기간이 걸치는 내 공약 전체를 공약을 만든 순서의 내림차순(최근에 만든 공약이 먼저)으로 반환합니다. 카드마다 조회 기간의 인증 수와 목표 수, 완료 여부를 함께 내려 앱이 전체, 인증 전, 완료 탭을 나눕니다. 기간은 시작일과 종료일을 포함해 최대 31일이며 넘거나 종료일이 시작일보다 빠르면 400입니다. 종료된 모임과 나간 모임의 공약은 포함하지 않습니다.",
    )
    @GetMapping("/promises")
    fun getPromises(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) startDate: LocalDate,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) endDate: LocalDate,
    ): ResponseEntity<ApiResponse<HomePromiseListResponse>> {
        val getHomePeriodCommand = GetHomePeriodCommand.of(startDate, endDate)

        return ApiResponse.ok(homeFacade.getPromises(userId, getHomePeriodCommand))
    }
}
