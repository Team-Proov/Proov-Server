package proov.domain.group.controller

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
import proov.domain.group.dto.request.UpdateGroupRequest
import proov.domain.group.dto.response.GroupLeavePreviewResponse
import proov.domain.group.service.GroupManagementService
import proov.global.auth.jwt.components.requireUserId
import proov.global.common.response.ApiResponse
import proov.global.common.validation.TsidFormat

@Tag(
    name = "Group",
    description = "모임 관리",
)
@RestController
@RequestMapping("/api/v1/groups/{groupId}")
class GroupManagementController(private val groupManagementService: GroupManagementService) {
    @Operation(
        summary = "모임 정보 수정 API",
        description = "모임장이 진행 중인 모임의 이름과 정원을 저장합니다. coverPhoto를 보내면 대표 이미지도 함께 변경합니다.",
    )
    @PutMapping
    fun updateGroup(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable @Pattern(regexp = TsidFormat.PATTERN) groupId: String,
        @Valid @RequestBody request: UpdateGroupRequest,
    ): ResponseEntity<ApiResponse<Unit>> {
        val userId = jwt.requireUserId()
        groupManagementService.updateGroup(groupId, userId, request.name, request.capacity, request.coverPhoto)

        return ApiResponse.ok()
    }

    @Operation(
        summary = "모임 종료 API",
        description = "모임장이 모임을 종료합니다. 최초 종료 시각과 기록은 유지합니다.",
    )
    @PostMapping("/end")
    fun endGroup(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable @Pattern(regexp = TsidFormat.PATTERN) groupId: String,
    ): ResponseEntity<ApiResponse<Unit>> {
        val userId = jwt.requireUserId()
        groupManagementService.endGroup(groupId, userId)

        return ApiResponse.ok()
    }

    @Operation(
        summary = "모임 참여자 내보내기 API",
        description = "모임장이 참여자를 내보내면 그 참여의 공약, 인증과 주고받은 응원을 삭제하고 이전 초대 코드를 폐기합니다. 새 코드로 다시 가입해도 이전 기록은 복원되지 않습니다.",
    )
    @DeleteMapping("/members/{memberId}")
    fun expelMember(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable @Pattern(regexp = TsidFormat.PATTERN) groupId: String,
        @PathVariable @Pattern(regexp = TsidFormat.PATTERN) memberId: String,
    ): ResponseEntity<ApiResponse<Unit>> {
        val userId = jwt.requireUserId()
        groupManagementService.expelMember(groupId, userId, memberId)

        return ApiResponse.ok()
    }

    @Operation(
        summary = "모임 나가기 미리보기 API",
        description = "나가기를 확인하기 전에 이 모임에서 사라질 내 공약과 인증, 그 공약과 인증에 받은 응원 수, 내가 보낸 응원 수를 보여줍니다.",
    )
    @GetMapping("/members/me/leave-preview")
    fun previewLeave(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable @Pattern(regexp = TsidFormat.PATTERN) groupId: String,
    ): ResponseEntity<ApiResponse<GroupLeavePreviewResponse>> {
        val userId = jwt.requireUserId()

        return ApiResponse.ok(groupManagementService.previewLeave(groupId, userId))
    }

    @Operation(
        summary = "모임 나가기 API",
        description = "이 모임의 내 공약과 인증, 그 대상에 받은 응원, 내가 보낸 응원을 삭제합니다. 재가입해도 이전 기록은 복원되지 않습니다.",
    )
    @DeleteMapping("/members/me")
    fun leaveGroup(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable @Pattern(regexp = TsidFormat.PATTERN) groupId: String,
    ): ResponseEntity<ApiResponse<Unit>> {
        val userId = jwt.requireUserId()
        groupManagementService.leaveGroup(groupId, userId)

        return ApiResponse.ok()
    }
}
