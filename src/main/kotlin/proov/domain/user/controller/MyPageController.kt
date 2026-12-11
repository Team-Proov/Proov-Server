package proov.domain.user.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import proov.domain.user.dto.response.MyPageResponse
import proov.domain.user.service.MyPageService
import proov.global.common.response.ApiResponse

@Tag(
    name = "User",
    description = "내 정보와 닉네임",
)
@RestController
class MyPageController(
    private val myPageService: MyPageService,
) {
    @Operation(
        summary = "마이페이지 조회 API",
        description = "내 닉네임과 회원 현지 날짜 기준 현재 및 최고 연속 인증 일수를 반환합니다. 같은 날의 인증은 한 번만 셉니다.",
    )
    @GetMapping("/api/v1/users/me/summary")
    fun getMyPage(
        @AuthenticationPrincipal(expression = "subject") userId: String,
    ): ResponseEntity<ApiResponse<MyPageResponse>> {
        return ApiResponse.ok(myPageService.getMyPage(userId))
    }
}
