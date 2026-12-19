package proov.domain.user.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.security.SecurityRequirements
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.user.dto.request.NicknameAvailabilityRequest
import proov.domain.user.dto.request.SignUpRequest
import proov.domain.user.dto.request.UpdateProfileRequest
import proov.domain.user.dto.response.NicknameAvailabilityResponse
import proov.domain.user.dto.response.NicknameSuggestionResponse
import proov.domain.user.dto.response.OnboardingResponse
import proov.domain.user.dto.response.UserProfileResponse
import proov.domain.user.facade.UserFacade
import proov.domain.user.service.UserService
import proov.global.common.response.ApiResponse

@Tag(
    name = "User",
    description = "회원 API",
)
@RestController
class UserController(
    private val userService: UserService,
    private val userFacade: UserFacade,
) {
    @Operation(
        summary = "회원가입 API",
        description = "로그인 시작 API에서 받은 loginToken과 소셜 ID 토큰을 닉네임과 함께 보내 회원가입하고 로그인 토큰을 발급합니다.",
    )
    @SecurityRequirements
    @PostMapping("/api/v1/users")
    fun signUp(
        @Valid @RequestBody request: SignUpRequest,
    ): ResponseEntity<ApiResponse<TokenResponse>> {
        val signUpCommand = request.toCommand()

        return ApiResponse.created(userFacade.signUp(signUpCommand))
    }

    @Operation(summary = "닉네임 사용 가능 여부 조회 API")
    @SecurityRequirements
    @GetMapping("/api/v1/nicknames/availability")
    fun getNicknameAvailability(
        @Valid request: NicknameAvailabilityRequest,
    ): ResponseEntity<ApiResponse<NicknameAvailabilityResponse>> {
        return ApiResponse.ok(NicknameAvailabilityResponse.of(userService.isNicknameAvailable(request.value)))
    }

    @Operation(summary = "내 기본 정보 조회 API")
    @GetMapping("/api/v1/users/me")
    fun getMyProfile(
        @AuthenticationPrincipal(expression = "subject") userId: String,
    ): ResponseEntity<ApiResponse<UserProfileResponse>> {
        return ApiResponse.ok(UserProfileResponse.from(userService.getById(userId)))
    }

    @Operation(
        summary = "내 온보딩 상태 조회 API",
        description = "모임 참여, 공약 만들기, 첫 인증 가운데 이어서 할 단계를 반환합니다. 온보딩을 마친 회원은 모임을 나가도 다시 안내하지 않습니다.",
    )
    @GetMapping("/api/v1/users/me/onboarding")
    fun getMyOnboarding(
        @AuthenticationPrincipal(expression = "subject") userId: String,
    ): ResponseEntity<ApiResponse<OnboardingResponse>> {
        return ApiResponse.ok(userFacade.getOnboarding(userId))
    }

    @Operation(
        summary = "내 프로필 수정 API",
        description = "가입과 같은 규칙으로 닉네임을 변경합니다. 변경이 완료되면 이전 닉네임은 다른 회원이 바로 사용할 수 있습니다.",
    )
    @PatchMapping("/api/v1/users/me")
    fun updateProfile(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @Valid @RequestBody request: UpdateProfileRequest,
    ): ResponseEntity<ApiResponse<UserProfileResponse>> {
        val updateProfileCommand = request.toCommand()

        return ApiResponse.ok(UserProfileResponse.from(userService.updateProfile(userId, updateProfileCommand)))
    }

    @Operation(
        summary = "회원가입용 익명 닉네임 추천 API",
        description = "가입 화면에 기본으로 채울 닉네임 한 개를 추천합니다. 추천한 닉네임은 예약하지 않으며 사용 가능 여부는 가입할 때 최종 판정합니다.",
    )
    @SecurityRequirements
    @GetMapping("/api/v1/nicknames/suggestion")
    fun suggestNickname(): ResponseEntity<ApiResponse<NicknameSuggestionResponse>> {
        return ApiResponse.ok(NicknameSuggestionResponse.of(userService.suggestNickname()))
    }
}
