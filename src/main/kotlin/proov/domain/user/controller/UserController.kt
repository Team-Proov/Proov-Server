package proov.domain.user.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.security.SecurityRequirements
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import proov.domain.user.dto.response.UserProfileResponse
import proov.domain.user.dto.response.NicknameAvailabilityResponse
import proov.domain.user.dto.request.NicknameAvailabilityRequest
import proov.domain.user.service.UserService
import proov.domain.user.dto.response.NicknameSuggestionResponse
import proov.global.common.response.ApiResponse

@Tag(name = "User", description = "내 정보와 닉네임")
@RestController
class UserController(
    private val userService: UserService,
) {
    @Operation(summary = "닉네임 사용 가능 여부 조회 API")
    @SecurityRequirements
    @GetMapping("/api/v1/nicknames/availability")
    fun nicknameAvailability(
        @Valid request: NicknameAvailabilityRequest,
    ): ResponseEntity<ApiResponse<NicknameAvailabilityResponse>> {
        return ApiResponse.ok(NicknameAvailabilityResponse.of(userService.isNicknameAvailable(request.value)))
    }

    @Operation(
        summary = "회원가입용 익명 닉네임 추천 API",
        description = "가입 전 프로필 화면에 표시할 닉네임을 추천합니다. 변경할 수 있으며 최종 사용 가능 여부는 가입할 때 결정됩니다.",
    )
    @SecurityRequirements
    @GetMapping("/api/v1/nicknames/suggestion")
    fun suggestNickname(): ResponseEntity<ApiResponse<NicknameSuggestionResponse>> {
        return ApiResponse.ok(NicknameSuggestionResponse(userService.suggestNickname()))
    }

    @Operation(summary = "내 기본 정보 조회 API")
    @GetMapping("/api/v1/users/me")
    fun me(
        @AuthenticationPrincipal(expression = "subject") userId: String,
    ): ResponseEntity<ApiResponse<UserProfileResponse>> {
        return ApiResponse.ok(UserProfileResponse.from(userService.getById(userId)))
    }
}
