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
import proov.domain.auth.dto.request.SignUpRequest
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.facade.AuthFacade
import proov.domain.user.dto.response.UserProfileResponse
import proov.domain.user.dto.response.NicknameAvailabilityResponse
import proov.domain.user.dto.request.NicknameAvailabilityRequest
import proov.domain.user.dto.request.UpdateProfileRequest
import proov.domain.user.facade.UserFacade
import proov.domain.user.service.UserService
import proov.global.common.response.ApiResponse

@Tag(name = "User", description = "내 정보와 닉네임")
@RestController
class UserController(
    private val userService: UserService,
    private val authFacade: AuthFacade,
    private val userFacade: UserFacade,
) {
    // 이전 앱 버전이 호출하는 /api/v1/auth 아래 두 경로도 같은 핸들러가 받는다. API 문서에는 /api/v1/users만 노출한다.
    @Operation(
        summary = "회원가입 API",
        description = "소셜 ID 토큰을 서버에서 검증한 뒤 닉네임을 저장하고 로그인 토큰을 발급합니다.",
    )
    @SecurityRequirements
    @PostMapping(value = ["/api/v1/users", "/api/v1/auth/sign-up", "/api/v1/auth/signup"])
    fun signUp(
        @Valid @RequestBody request: SignUpRequest,
    ): ResponseEntity<ApiResponse<TokenResponse>> {
        val signUpCommand = request.toCommand()

        return ApiResponse.created(authFacade.signUp(signUpCommand))
    }

    @Operation(summary = "닉네임 사용 가능 여부 조회 API")
    @SecurityRequirements
    @GetMapping("/api/v1/nicknames/availability")
    fun nicknameAvailability(
        @Valid request: NicknameAvailabilityRequest,
    ): ResponseEntity<ApiResponse<NicknameAvailabilityResponse>> {
        return ApiResponse.ok(NicknameAvailabilityResponse.of(userService.isNicknameAvailable(request.value)))
    }

    @Operation(
        summary = "내 기본 정보 조회 API",
        description = "내 닉네임과 시간대, 프로필 사진을 반환합니다. 프로필 사진을 설정하지 않았으면 profilePhoto가 null이며 앱이 기본 이미지를 표시합니다.",
    )
    @GetMapping("/api/v1/users/me")
    fun me(
        @AuthenticationPrincipal(expression = "subject") userId: String,
    ): ResponseEntity<ApiResponse<UserProfileResponse>> {
        return ApiResponse.ok(userFacade.getProfile(userId))
    }

    @Operation(
        summary = "내 닉네임 수정 가능 여부 조회 API",
        description = "프로필 수정 화면에서 가입과 같은 규칙으로 닉네임을 검사합니다. 본인이 현재 쓰는 닉네임은 사용 가능으로 응답합니다.",
    )
    @GetMapping("/api/v1/users/me/nickname/availability")
    fun getMyNicknameAvailability(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @Valid request: NicknameAvailabilityRequest,
    ): ResponseEntity<ApiResponse<NicknameAvailabilityResponse>> {
        val isNicknameAvailable = userService.isNicknameAvailableForUser(userId, request.value)

        return ApiResponse.ok(NicknameAvailabilityResponse.of(isNicknameAvailable))
    }

    @Operation(
        summary = "내 프로필 수정 API",
        description = "이번에 바꿀 항목만 보냅니다. nickname은 프로필 수정 화면의 닉네임을, timeZone은 앱이 확인한 기기 시간대를 저장합니다. " +
            "photoId로 프로필 사진을 바꾸고 resetPhoto가 true면 기본 이미지로 되돌립니다. " +
            "생략한 항목은 유지하며, 한 항목이라도 실패하면 아무것도 바꾸지 않습니다.",
    )
    @PatchMapping("/api/v1/users/me")
    fun updateProfile(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @Valid @RequestBody request: UpdateProfileRequest,
    ): ResponseEntity<ApiResponse<UserProfileResponse>> {
        val updateProfileCommand = request.toCommand()

        return ApiResponse.ok(userFacade.updateProfile(userId, updateProfileCommand))
    }
}
