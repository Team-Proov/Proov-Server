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
        description = "로그인 시작 API에서 받은 loginToken과 소셜 ID 토큰을 닉네임과 함께 보내 회원가입하고 로그인 토큰을 발급합니다. " +
            "Apple은 로그인 API에 보낸 authorizationCode도 함께 보내야 하며, 없으면 400 INVALID_INPUT입니다. " +
            "서버가 이 코드를 Apple에서 교환할 때 이미 쓴 코드이거나 ID 토큰과 다른 계정의 코드이면 401 INVALID_ID_TOKEN이므로 " +
            "Apple 로그인부터 다시 진행합니다. Apple 서버에 연결하지 못하면 503 SOCIAL_LOGIN_UNAVAILABLE입니다. " +
            "교환한 코드는 다시 쓸 수 없으므로, 교환 뒤에 닉네임 중복 같은 이유로 가입이 실패하면 Apple 로그인으로 새 코드를 받아 다시 보냅니다.",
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
