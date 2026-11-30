package proov.domain.auth.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.security.SecurityRequirements
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import proov.domain.auth.dto.request.LoginRequest
import proov.domain.auth.dto.request.LoginChallengeRequest
import proov.domain.auth.dto.response.LoginChallengeResponse
import proov.domain.auth.store.LoginChallengeStore
import proov.domain.user.enums.SocialProvider
import proov.domain.auth.dto.request.RefreshRequest
import proov.domain.auth.dto.response.LoginResponse
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.facade.AuthFacade
import proov.domain.auth.service.AuthService
import proov.global.auth.jwt.components.AccessTokenGenerator
import proov.global.auth.jwt.components.requireUserId
import proov.global.common.response.ApiResponse
import proov.global.common.validation.requireText

@Tag(name = "Auth", description = "소셜 로그인·재발급·로그아웃")
@RestController
@RequestMapping("/api/v1/auth")
class AuthController(
    private val authFacade: AuthFacade,
    private val authService: AuthService,
    private val challengeStore: LoginChallengeStore,
) {
    @Operation(summary = "소셜 로그인 시도 발급", description = "SDK 로그인 전에 호출합니다. nonce를 SDK에 전달하고 loginToken을 로그인 요청에 제출합니다.")
    @SecurityRequirements
    @PostMapping("/challenges")
    fun challenge(
        @Valid @RequestBody request: LoginChallengeRequest,
    ): ResponseEntity<ApiResponse<LoginChallengeResponse>> {
        return ApiResponse.ok(challengeStore.issue(SocialProvider.ofIgnoreCase(request.provider)))
    }

    @Operation(
        summary = "소셜 로그인",
        description = "200 응답의 status는 SIGNED_IN 또는 SIGNUP_REQUIRED입니다. 가입이 필요하면 Redis 가입 토큰을 반환합니다.",
    )
    @SecurityRequirements
    @PostMapping("/login")
    fun login(
        @Valid @RequestBody request: LoginRequest,
    ): ResponseEntity<ApiResponse<LoginResponse>> {
        val loginResponse = authFacade.login(request.toCommand())
        return ApiResponse.ok(loginResponse)
    }

    @Operation(
        summary = "토큰 재발급",
        description = "기존 Refresh Token을 사용 처리하고 새 토큰 쌍을 반환합니다. 동시 중복은 409, 유예 이후 재사용은 세션을 폐기합니다.",
    )
    @SecurityRequirements
    @PostMapping("/refresh")
    fun refresh(
        @Valid @RequestBody request: RefreshRequest,
    ): ResponseEntity<ApiResponse<TokenResponse>> {
        val tokenResponse = authFacade.refresh(request.refreshToken.requireText())
        return ApiResponse.ok(tokenResponse)
    }

    @Operation(
        summary = "현재 세션 로그아웃",
        description = "현재 기기 로그인 세션의 Access·Refresh Token을 모두 차단합니다. 요청 본문은 없습니다.",
    )
    @PostMapping("/logout")
    fun logout(
        @AuthenticationPrincipal jwt: Jwt,
    ): ResponseEntity<ApiResponse<Unit>> {
        authService.logout(jwt.requireUserId(), jwt.getClaimAsString(AccessTokenGenerator.SESSION_ID).requireText())
        return ApiResponse.ok()
    }
}
