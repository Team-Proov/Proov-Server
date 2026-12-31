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
import proov.domain.s3.dto.response.ImageUploadUrlResponse
import proov.domain.user.dto.request.IssueSignUpImageUploadUrlRequest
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
        summary = "회원가입용 프로필 사진 업로드 주소 발급 API",
        description = "가입할 계정의 provider, idToken, loginToken을 검증해 10MB 이하의 JPEG 또는 PNG 사진 한 장을 올릴 주소를 발급합니다. " +
            "앱은 If-None-Match를 포함한 uploadHeaders를 그대로 보내 S3에 한 번만 PUT할 수 있습니다. " +
            "같은 인증 정보와 imageId를 회원가입 API에 보내면 서버가 파일을 확인합니다. 별도 완료 확인 요청은 필요 없습니다.",
    )
    @SecurityRequirements
    @PostMapping("/api/v1/users/profile-image/upload-url")
    fun issueSignUpImageUploadUrl(
        @Valid @RequestBody request: IssueSignUpImageUploadUrlRequest,
    ): ResponseEntity<ApiResponse<ImageUploadUrlResponse>> {
        val command = request.toCommand()

        return ApiResponse.created(userFacade.issueSignUpImageUploadUrl(command))
    }

    @Operation(
        summary = "회원가입 API",
        description = "로그인 시작 API에서 받은 loginToken과 소셜 ID 토큰을 닉네임과 함께 보내 가입합니다. " +
            "imageId를 보내면 같은 가입 시도에서 올린 프로필 사진을 확인해 연결하고, 생략하면 기본 이미지를 사용합니다.",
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

    @Operation(
        summary = "내 기본 정보 조회 API",
        description = "내 닉네임과 프로필 사진을 반환합니다. 프로필 사진을 설정하지 않았으면 profileImage가 null입니다.",
    )
    @GetMapping("/api/v1/users/me")
    fun getMyProfile(
        @AuthenticationPrincipal(expression = "subject") userId: String,
    ): ResponseEntity<ApiResponse<UserProfileResponse>> {
        return ApiResponse.ok(userFacade.getProfile(userId))
    }

    @Operation(
        summary = "내 프로필 수정 API",
        description = "이번에 바꿀 항목만 보냅니다. nickname은 가입과 같은 규칙으로 변경하고, 이전 닉네임은 다른 회원이 바로 사용할 수 있습니다. " +
            "imageId로 프로필 사진을 바꾸고 resetImage가 true면 기본 이미지로 되돌립니다. 한 항목이라도 실패하면 아무것도 바꾸지 않습니다.",
    )
    @PatchMapping("/api/v1/users/me")
    fun updateProfile(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @Valid @RequestBody request: UpdateProfileRequest,
    ): ResponseEntity<ApiResponse<UserProfileResponse>> {
        val updateProfileCommand = request.toCommand()

        return ApiResponse.ok(userFacade.updateProfile(userId, updateProfileCommand))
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
