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
import proov.global.common.response.ApiResponse
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import proov.domain.auth.dto.request.SignUpRequest
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.facade.AuthFacade
import proov.domain.user.dto.request.UpdateProfileRequest
import proov.domain.user.service.UserProfileService

@Tag(
    name = "User",
    description = "내 정보와 닉네임",
)
@RestController
class UserController(
    private val userService: UserService,
    private val authFacade: AuthFacade,
    private val userProfileService: UserProfileService,
) {
    @Operation(
        summary = "회원가입 API",
        description = "소셜 ID 토큰을 서버에서 검증한 뒤 닉네임을 저장하고 로그인 토큰을 발급합니다.",
    )
    @SecurityRequirements
    @PostMapping(value = ["/api/v1/users", "/api/v1/auth/sign-up", "/api/v1/auth/signup"])
    fun signUp(
        @Valid @RequestBody request: SignUpRequest,
    ): ResponseEntity<ApiResponse<TokenResponse>> {
        return ApiResponse.created(authFacade.signUp(request.toCommand()))
    }

    @Operation(summary = "닉네임 사용 가능 여부 조회 API")
    @SecurityRequirements
    @GetMapping("/api/v1/nicknames/availability")
    fun nicknameAvailability(
        @Valid request: NicknameAvailabilityRequest,
    ): ResponseEntity<ApiResponse<NicknameAvailabilityResponse>> {
        return ApiResponse.ok(NicknameAvailabilityResponse.from(userService.isNicknameAvailable(request.value)))
    }

    @Operation(
        summary = "내 기본 정보 조회 API",
        description = "내 닉네임과 프로필 사진의 임시 조회 URL을 반환합니다. 사진이 없으면 앱에서 닉네임 마지막 단어의 첫 글자를 표시합니다.",
    )
    @GetMapping("/api/v1/users/me")
    fun me(
        @AuthenticationPrincipal(expression = "subject") userId: String,
    ): ResponseEntity<ApiResponse<UserProfileResponse>> {
        return ApiResponse.ok(userProfileService.getProfile(userId))
    }

    @Operation(
        summary = "내 닉네임 수정 가능 여부 조회 API",
        description = "마이페이지에서 가입과 동일한 정책으로 검사하며, 본인의 현재 닉네임은 사용 가능으로 응답합니다.",
    )
    @GetMapping("/api/v1/users/me/nickname/availability")
    fun editableNickname(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @Valid request: NicknameAvailabilityRequest,
    ): ResponseEntity<ApiResponse<NicknameAvailabilityResponse>> {
        val available = userService.isNicknameAvailableForEdit(userId, request.value)

        return ApiResponse.ok(NicknameAvailabilityResponse.from(available))
    }

    @Operation(
        summary = "내 프로필 수정 API",
        description = "닉네임과 사진을 한 번에 저장합니다. photoId로 교체하고 resetPhoto로 기본 이미지로 복귀합니다. 생략한 설정은 유지합니다.",
    )
    @PatchMapping("/api/v1/users/me")
    fun updateProfile(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @Valid @RequestBody request: UpdateProfileRequest,
    ): ResponseEntity<ApiResponse<UserProfileResponse>> {
        return ApiResponse.ok(userProfileService.updateProfile(userId, request))
    }
}
