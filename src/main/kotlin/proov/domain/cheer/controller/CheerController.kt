package proov.domain.cheer.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import proov.domain.cheer.dto.request.SendCheerRequest
import proov.domain.cheer.dto.response.CheerSentResponse
import proov.domain.cheer.dto.response.ReceivedCheerResponse
import proov.domain.cheer.facade.CheerFacade
import proov.global.common.response.ApiResponse

@Tag(
    name = "Cheer",
    description = "응원 API",
)
@RestController
class CheerController(
    private val cheerFacade: CheerFacade,
) {
    @Operation(summary = "공약 응원 보내기 API")
    @PostMapping("/api/v1/promises/{promiseId}/cheers")
    fun sendPromiseCheer(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable promiseId: String,
        @Valid @RequestBody request: SendCheerRequest,
    ): ResponseEntity<ApiResponse<CheerSentResponse>> {
        val command = request.toPromiseCheerCommand(promiseId)

        return ApiResponse.created(cheerFacade.sendPromiseCheer(userId, command))
    }

    @Operation(summary = "인증 응원 보내기 API")
    @PostMapping("/api/v1/verifications/{verificationId}/cheers")
    fun sendVerificationCheer(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable verificationId: String,
        @Valid @RequestBody request: SendCheerRequest,
    ): ResponseEntity<ApiResponse<CheerSentResponse>> {
        val command = request.toVerificationCheerCommand(verificationId)

        return ApiResponse.created(cheerFacade.sendVerificationCheer(userId, command))
    }

    @Operation(summary = "공약별 받은 응원 조회 API")
    @GetMapping("/api/v1/promises/{promiseId}/cheers")
    fun getPromiseReceivedCheers(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable promiseId: String,
    ): ResponseEntity<ApiResponse<List<ReceivedCheerResponse>>> {
        return ApiResponse.ok(cheerFacade.getPromiseReceivedCheers(userId, promiseId))
    }
}
