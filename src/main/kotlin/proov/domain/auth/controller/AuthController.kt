package proov.domain.auth.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.security.SecurityRequirements
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import proov.domain.auth.dto.request.LoginRequest
import proov.domain.auth.dto.request.LoginChallengeRequest
import proov.domain.auth.dto.response.LoginChallengeResponse
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.service.AuthService
import proov.domain.auth.service.LoginChallengeService
import proov.global.common.response.ApiResponse

@Tag(name = "Auth", description = "소셜 로그인")
@SecurityRequirements
@RestController
@RequestMapping("/api/v1/auth")
class AuthController(
    private val authService: AuthService,
    private val loginChallengeService: LoginChallengeService,
) {

    @Operation(summary = "소셜 로그인 시도 발급", description = "nonce를 SDK에 전달하고 로그인 시 loginToken을 함께 보냅니다. 기본 5분 동안 한 번만 사용할 수 있습니다.")
    @PostMapping("/challenges")
    fun challenge(
        @Valid @RequestBody request: LoginChallengeRequest,
    ): ResponseEntity<ApiResponse<LoginChallengeResponse>> {
        return ApiResponse.ok(loginChallengeService.issue(request.toCommand()))
    }

    @Operation(
        summary = "소셜 로그인",
        description = "애플, 카카오, 구글 ID 토큰으로 로그인합니다. 가입되지 않은 계정이면 404 SIGNUP_REQUIRED를 반환합니다.",
    )
    @PostMapping("/login")
    fun login(
        @Valid @RequestBody request: LoginRequest,
    ): ResponseEntity<ApiResponse<TokenResponse>> {
        return ApiResponse.ok(authService.login(request.toCommand()))
    }
}
