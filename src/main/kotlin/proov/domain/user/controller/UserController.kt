package proov.domain.user.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.security.SecurityRequirements
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.Size
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.facade.AuthFacade
import proov.domain.user.dto.request.SignupRequest
import proov.domain.user.dto.request.WithdrawalRequest
import proov.domain.user.dto.response.MeResponse
import proov.domain.user.dto.response.NicknameAvailabilityResponse
import proov.domain.user.dto.response.WithdrawalResponse
import proov.domain.user.model.Nickname
import proov.domain.user.service.UserService
import proov.global.common.response.ApiResponse
import proov.global.common.validation.requireText
import proov.global.auth.jwt.components.requireUserId

@Tag(name = "User", description = "회원가입·내 정보·탈퇴")
@RestController
@RequestMapping("/api/v1")
class UserController(
    private val authFacade: AuthFacade,
    private val userService: UserService,
) {
    @Operation(
        summary = "회원가입",
        description = "가입 토큰의 소셜 신원과 닉네임을 저장하고 첫 토큰 쌍을 발급합니다. 실패하면 가입 토큰의 남은 TTL 안에서 재시도할 수 있습니다.",
    )
    @SecurityRequirements
    @PostMapping("/users")
    fun signup(
        @Valid @RequestBody request: SignupRequest,
    ): ResponseEntity<ApiResponse<TokenResponse>> {
        val tokenResponse = authFacade.signup(request.signupToken.requireText(), request.nickname.requireText())
        return ApiResponse.created(tokenResponse)
    }

    @Operation(
        summary = "닉네임 사용 가능 여부",
        description = "문자·길이·금칙어 위반은 400, 정상 조회는 available을 반환합니다. 조회 결과는 닉네임 예약이 아닙니다.",
    )
    @SecurityRequirements
    @GetMapping("/nicknames/availability")
    fun nicknameAvailability(
        @RequestParam @Size(max = 120) value: String,
    ): ResponseEntity<ApiResponse<NicknameAvailabilityResponse>> {
        val available = userService.isNicknameAvailable(Nickname.of(value))
        return ApiResponse.ok(NicknameAvailabilityResponse.of(available))
    }

    @Operation(summary = "내 기본 정보")
    @GetMapping("/users/me")
    fun me(
        @AuthenticationPrincipal jwt: Jwt,
    ): ResponseEntity<ApiResponse<MeResponse>> {
        val user = userService.getById(jwt.requireUserId())
        return ApiResponse.ok(MeResponse.from(user))
    }

    @Operation(
        summary = "회원탈퇴",
        description = "계정과 세션을 삭제한 뒤 제공자 연결을 해제합니다. PENDING이면 재시도하며, 이전 Apple 토큰이 없으면 MANUAL_REQUIRED와 안내 URL을 반환합니다.",
    )
    @PostMapping("/users/me/withdrawal")
    fun withdraw(
        @AuthenticationPrincipal jwt: Jwt,
        @Valid @RequestBody request: WithdrawalRequest,
    ): ResponseEntity<ApiResponse<WithdrawalResponse>> {
        val reason = request.validatedReason()
        val detail = request.validatedDetail(reason)
        val response = authFacade.withdraw(jwt.requireUserId(), reason, detail)
        return ApiResponse.ok(response)
    }
}
