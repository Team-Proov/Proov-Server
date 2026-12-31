package proov.domain.auth.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.security.SecurityRequirements
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import proov.domain.auth.dto.request.LoginRequest
import proov.domain.auth.dto.request.LoginStartRequest
import proov.domain.auth.dto.request.RefreshTokenRequest
import proov.domain.auth.dto.request.WithdrawalRequest
import proov.domain.auth.dto.response.LoginResponse
import proov.domain.auth.dto.response.LoginStartResponse
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.dto.response.WithdrawalResponse
import proov.domain.auth.facade.AuthFacade
import proov.global.common.response.ApiResponse

@Tag(
    name = "Auth",
    description = "AUTH 인증 API",
)
@SecurityRequirements
@RestController
@RequestMapping("/api/v1/auth")
class AuthController(
    private val authFacade: AuthFacade,
) {

    @Operation(
        summary = "로그인 시작 API",
        description = "소셜 로그인 화면을 열기 전에 호출합니다. 응답의 nonce는 소셜 SDK의 로그인 요청에 그대로 넣고, " +
            "loginToken은 로그인 API와 회원가입 API에 함께 보냅니다. 두 값은 expiresAt까지 한 번만 사용할 수 있습니다.",
    )
    @PostMapping("/login/start")
    fun startLogin(
        @Valid @RequestBody request: LoginStartRequest,
    ): ResponseEntity<ApiResponse<LoginStartResponse>> {
        val loginStartCommand = request.toCommand()

        return ApiResponse.ok(authFacade.startLogin(loginStartCommand))
    }

    @Operation(
        summary = "소셜 로그인 API",
        description = "로그인 시작 API에서 받은 loginToken과, 같은 응답의 nonce로 발급받은 소셜 ID 토큰을 함께 보냅니다. " +
            "기존 회원은 로그인 토큰을, 미가입 계정은 프로필 입력이 필요하다는 결과만 반환합니다. " +
            "미가입 계정의 loginToken은 회원가입 API에서 다시 사용합니다. " +
            "Apple은 Apple 로그인으로 받은 authorizationCode도 함께 보내야 하며, 없으면 400 INVALID_INPUT입니다. " +
            "서버가 이 코드를 Apple에서 교환할 때 이미 쓴 코드이거나 ID 토큰과 다른 계정의 코드이면 401 INVALID_ID_TOKEN이므로 " +
            "Apple 로그인부터 다시 진행합니다. Apple 서버에 연결하지 못하면 503 SOCIAL_LOGIN_UNAVAILABLE이며 " +
            "로그인 시도는 사용 처리되지 않으므로 잠시 후 같은 요청을 다시 보낼 수 있습니다.",
    )
    @PostMapping("/login")
    fun login(
        @Valid @RequestBody request: LoginRequest,
    ): ResponseEntity<ApiResponse<LoginResponse>> {
        return ApiResponse.ok(authFacade.login(request.toCommand()))
    }

    @Operation(
        summary = "토큰 재발급 API",
        description = "Proov는 로그인할 때마다 세션 ID(sid)를 발급합니다. 요청 본문에 Refresh Token을 보내면 " +
            "해당 토큰을 사용 처리하고 같은 sid의 새 Access Token과 Refresh Token을 발급합니다. " +
            "세션 만료 시각은 최초 로그인 때 정한 값으로 유지됩니다. 기존 Access Token은 세션이 유효한 동안 " +
            "각 토큰의 만료 시각까지 사용할 수 있습니다.",
    )
    @PostMapping("/refresh")
    fun refresh(
        @Valid @RequestBody request: RefreshTokenRequest,
    ): ResponseEntity<ApiResponse<TokenResponse>> {
        return ApiResponse.ok(authFacade.refresh(request.refreshToken))
    }

    @Operation(
        summary = "로그아웃 API",
        description = "요청 본문에 Refresh Token을 보내면 그 토큰의 세션 ID(sid)에 속한 모든 Refresh Token을 폐기합니다. " +
            "같은 sid를 담은 모든 Access Token은 다음 보호 API 요청부터 거절됩니다. " +
            "다른 로그인 세션의 토큰은 계속 사용할 수 있습니다.",
    )
    @PostMapping("/logout")
    fun logout(
        @Valid @RequestBody request: RefreshTokenRequest,
    ): ResponseEntity<ApiResponse<Unit>> {
        authFacade.logout(request.refreshToken)

        return ApiResponse.ok()
    }

    // 이 컨트롤러의 다른 API와 달리 로그인이 필요하다. Security가 Access Token을 검증한 뒤 JWT의 sub에서 회원 ID만 주입한다.
    @Operation(
        summary = "회원탈퇴 API",
        description = "회원을 삭제하고 모든 기기의 로그인 세션을 폐기합니다. 탈퇴는 이 응답으로 완료되며 되돌릴 수 없습니다. " +
            "참여한 모임에서 내 공약, 인증과 주고받은 응원을 지우고 내가 만든 모임은 종료합니다. 다른 멤버의 기록은 유지합니다. " +
            "revocationStatus는 소셜 계정 연결 해제의 진행 상태입니다. PENDING이면 해제가 아직 끝나지 않았고, " +
            "재시도 스케줄러가 실행되는 서버에서만 서버가 이어서 재시도합니다. " +
            "해제가 끝날 때까지 같은 소셜 계정의 로그인과 재가입은 409로 거절됩니다. " +
            "MANUAL_REQUIRED이면 서버가 해제할 수 없는 연결이라 revocationUrl의 안내대로 회원이 직접 해제하며, 재가입은 막지 않습니다.",
    )
    @SecurityRequirement(name = "bearer")
    @PostMapping("/withdrawal")
    fun withdraw(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @Valid @RequestBody request: WithdrawalRequest,
    ): ResponseEntity<ApiResponse<WithdrawalResponse>> {
        val withdrawalCommand = request.toCommand()

        return ApiResponse.ok(authFacade.withdraw(userId, withdrawalCommand))
    }
}
