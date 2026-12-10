package proov.domain.promise.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.Pattern
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import proov.domain.promise.dto.request.SavePromiseRequest
import proov.domain.promise.dto.response.PromiseDetailResponse
import proov.domain.promise.dto.response.PromiseSavedResponse
import proov.domain.promise.service.PromiseService
import proov.global.auth.jwt.components.requireUserId
import proov.global.common.response.ApiResponse
import proov.global.common.validation.TsidFormat

@Tag(
    name = "Promise",
    description = "모임 공약",
)
@RestController
@RequestMapping("/api/v1/promises")
class PromiseController(
    private val promiseService: PromiseService,
) {
    @Operation(
        summary = "공약 생성 API",
        description = "내가 참여 중인 모임에 공약을 만듭니다. verificationMethods에는 TEXT, PHOTO 중 하나 또는 둘 다 지정할 수 있습니다. 생략하면 TEXT입니다.",
    )
    @PostMapping
    fun createPromise(
        @AuthenticationPrincipal jwt: Jwt,
        @RequestBody @Valid request: SavePromiseRequest,
    ): ResponseEntity<ApiResponse<PromiseSavedResponse>> {
        return ApiResponse.created(
            promiseService.createPromise(
                jwt.requireUserId(),
                request,
            ),
        )
    }

    @Operation(
        summary = "공약 상세 조회 API",
        description = "같은 모임 참여자에게 공약의 인증 방식, 일정, 실적과 본인 작성 여부를 반환합니다.",
    )
    @GetMapping("/{promiseId}")
    fun getPromiseDetail(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable @Pattern(regexp = TsidFormat.PATTERN) promiseId: String,
    ): ResponseEntity<ApiResponse<PromiseDetailResponse>> {
        return ApiResponse.ok(
            promiseService.getPromiseDetail(
                jwt.requireUserId(),
                promiseId,
            ),
        )
    }

    @Operation(
        summary = "공약 수정 API",
        description = "작성자가 최대 세 번 수정할 수 있습니다. 인증 방식을 생략하면 기존 방식을 유지하고 같은 내용의 재요청은 수정 횟수를 차감하지 않습니다.",
    )
    @PutMapping("/{promiseId}")
    fun updatePromise(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable @Pattern(regexp = TsidFormat.PATTERN) promiseId: String,
        @RequestBody @Valid request: SavePromiseRequest,
    ): ResponseEntity<ApiResponse<PromiseSavedResponse>> {
        return ApiResponse.ok(
            promiseService.updatePromise(
                jwt.requireUserId(),
                promiseId,
                request,
            ),
        )
    }

    @Operation(
        summary = "공약 삭제 API",
        description = "공약 작성자가 삭제하면 모임과 내 기록 조회에서 해당 공약이 사라집니다.",
    )
    @DeleteMapping("/{promiseId}")
    fun deletePromise(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable @Pattern(regexp = TsidFormat.PATTERN) promiseId: String,
    ): ResponseEntity<ApiResponse<Unit>> {
        promiseService.deletePromise(
            jwt.requireUserId(),
            promiseId,
        )

        return ApiResponse.ok()
    }
}
