package proov.domain.cheer.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.Pattern
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import proov.domain.cheer.dto.request.SendCheerRequest
import proov.domain.cheer.dto.response.CheerSentResponse
import proov.domain.cheer.dto.response.MyPromiseCheerResponse
import proov.domain.cheer.dto.response.ReceivedCheerResponse
import proov.domain.cheer.service.CheerService
import proov.global.auth.jwt.components.requireUserId
import proov.global.common.response.ApiResponse
import proov.global.common.validation.TsidFormat

@Tag(
    name = "Cheer",
    description = "모임원 응원",
)
@RestController
class CheerController(
    private val cheerService: CheerService,
) {
    @Operation(
        summary = "응원 보내기 API",
        description = "같은 모임 친구의 공약에 응원을 보냅니다. 인증 ID를 보내면 해당 공약의 인증에 응원을 남깁니다.",
    )
    @PostMapping("/api/v1/promises/{promiseId}/cheers")
    fun sendCheer(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable @Pattern(regexp = TsidFormat.PATTERN) promiseId: String,
        @RequestBody @Valid request: SendCheerRequest,
    ): ResponseEntity<ApiResponse<CheerSentResponse>> {
        val sent = cheerService.sendCheer(
            jwt.requireUserId(),
            promiseId,
            request,
        )

        return ApiResponse.created(sent)
    }

    @Operation(
        summary = "내가 공약에 보낸 응원 조회 API",
        description = "모임에서 볼 수 있는 공약에 내가 직접 보낸 가장 최근 응원의 종류와 시각을 반환합니다. 보낸 적이 없으면 두 값은 null입니다.",
    )
    @GetMapping("/api/v1/promises/{promiseId}/cheers/me")
    fun getMyPromiseCheer(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable @Pattern(regexp = TsidFormat.PATTERN) promiseId: String,
    ): ResponseEntity<ApiResponse<MyPromiseCheerResponse>> {
        val userId = jwt.requireUserId()

        return ApiResponse.ok(
            cheerService.getMyPromiseCheer(userId, promiseId),
        )
    }

    @Operation(
        summary = "공약별 받은 응원 조회 API",
        description = "같은 모임의 공약과 그 인증에 받은 응원을 종류별로 합산하고 마지막 수신 시각이 최근인 순서로 반환합니다.",
    )
    @GetMapping("/api/v1/promises/{promiseId}/cheers")
    fun getPromiseReceivedCheers(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable @Pattern(regexp = TsidFormat.PATTERN) promiseId: String,
    ): ResponseEntity<ApiResponse<List<ReceivedCheerResponse>>> {
        val userId = jwt.requireUserId()

        return ApiResponse.ok(cheerService.getPromiseReceivedCheers(userId, promiseId))
    }

    @Operation(
        summary = "받은 응원 조회 API",
        description = "한 번 이상 받은 응원 종류를 최근 수신 순으로 조회합니다. 공약 ID를 지정하면 내 공약 한 개의 응원을 조회합니다.",
    )
    @GetMapping("/api/v1/users/me/cheers")
    fun getReceivedCheers(
        @AuthenticationPrincipal jwt: Jwt,
        @RequestParam(required = false) @Pattern(regexp = TsidFormat.PATTERN) promiseId: String?,
    ): ResponseEntity<ApiResponse<List<ReceivedCheerResponse>>> {
        val received = cheerService.getReceivedCheers(
            jwt.requireUserId(),
            promiseId,
        )

        return ApiResponse.ok(received)
    }
}
