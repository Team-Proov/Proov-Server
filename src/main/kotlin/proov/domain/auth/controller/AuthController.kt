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
import proov.domain.auth.dto.request.SignUpRequest
import proov.domain.auth.dto.response.LoginResponse
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.facade.AuthFacade
import proov.global.common.response.ApiResponse

@Tag(
    name = "Auth",
    description = "인증 API",
)
@SecurityRequirements
@RestController
@RequestMapping("/api/v1/auth")
class AuthController(
    private val authFacade: AuthFacade,
) {

    @Operation(
        summary = "소셜 로그인 API",
        description = "기존 회원은 로그인 토큰을, 미가입 계정은 프로필 입력이 필요하다는 결과만 반환합니다.",
    )
    @PostMapping("/login")
    fun login(
        @Valid @RequestBody request: LoginRequest,
    ): ResponseEntity<ApiResponse<LoginResponse>> {
        return ApiResponse.ok(authFacade.login(request.toCommand()))
    }

    @Operation(
        summary = "회원가입 API",
        description = "소셜 ID 토큰을 서버에서 검증한 뒤 닉네임을 저장하고 로그인 토큰을 발급합니다.",
    )
    @PostMapping(value = ["/sign-up", "/signup"])
    fun signUp(
        @Valid @RequestBody request: SignUpRequest,
    ): ResponseEntity<ApiResponse<TokenResponse>> {
        return ApiResponse.created(authFacade.signUp(request.toCommand()))
    }
}
