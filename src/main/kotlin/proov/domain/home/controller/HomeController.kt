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
        description = "현재 참여 중인 모임에서 내가 만든 공약을 최신 생성순으로 반환합니다. " +
            "오늘 인증 횟수와 연속 일수는 회원의 현지 날짜를 기준으로 계산하고, 공약이 없어도 온보딩 완료 여부를 반환합니다.",
    )
    @GetMapping
    fun getHome(
        @AuthenticationPrincipal jwt: Jwt,
    ): ResponseEntity<ApiResponse<HomeResponse>> {
        return ApiResponse.ok(homeService.getHome(jwt.requireUserId()))
    }
}
