package proov.domain.home.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import proov.domain.home.dto.response.HomeResponse
import proov.domain.home.service.HomeService
import proov.global.auth.jwt.components.requireUserId
import proov.global.common.response.ApiResponse

@Tag(
    name = "Home",
    description = "앱 홈",
)
@RestController
@RequestMapping("/api/v1/home")
class HomeController(
    private val homeService: HomeService,
) {
    @Operation(
        summary = "홈 조회 API",
        description = "오늘 진행 중인 내 공약을 최근 참여한 모임부터 반환합니다. " +
            "회원 현지 날짜의 인증 수, 월요일부터 일요일까지의 기록, 이번 주 진행 공약의 평균 달성률과 다음 온보딩 단계를 제공합니다.",
    )
    @GetMapping
    fun getHome(
        @AuthenticationPrincipal jwt: Jwt,
    ): ResponseEntity<ApiResponse<HomeResponse>> {
        return ApiResponse.ok(homeService.getHome(jwt.requireUserId()))
    }
}
