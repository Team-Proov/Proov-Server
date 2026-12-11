package proov.domain.group.controller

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
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import proov.domain.group.dto.request.CreateGroupRequest
import proov.domain.group.dto.request.InviteCodeRequest
import proov.domain.group.dto.response.GroupCreatedResponse
import proov.domain.group.dto.response.GroupInvitationResponse
import proov.domain.group.dto.response.GroupJoinedResponse
import proov.domain.group.dto.response.GroupPreviewResponse
import proov.domain.group.service.GroupMembershipService
import proov.domain.group.service.GroupService
import proov.global.auth.jwt.components.requireUserId
import proov.global.common.response.ApiResponse
import proov.global.common.validation.TsidFormat

@Tag(
    name = "Group",
    description = "모임 생성과 초대 및 참여",
)
@RestController
@RequestMapping("/api/v1/groups")
class GroupController(
    private val groupService: GroupService,
    private val membershipService: GroupMembershipService,
) {
    @Operation(
        summary = "모임 생성 API",
        description = "모임을 만들고 요청한 회원을 모임장으로 등록합니다. 모임장도 정원에 포함됩니다.",
    )
    @PostMapping
    fun createGroup(
        @AuthenticationPrincipal jwt: Jwt,
        @Valid @RequestBody request: CreateGroupRequest,
    ): ResponseEntity<ApiResponse<GroupCreatedResponse>> {
        return ApiResponse.created(
            groupService.create(
                jwt.requireUserId(),
                request.toCommand(),
            ),
        )
    }

    @Operation(
        summary = "참여 중인 모임의 초대 코드 조회 API",
        description = "모임장과 현재 참여자는 진행 중인 모임의 초대 코드를 조회하여 공유할 수 있습니다.",
    )
    @GetMapping("/{groupId}/invitation-code")
    fun getInvitationCode(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable @Pattern(regexp = TsidFormat.PATTERN) groupId: String,
    ): ResponseEntity<ApiResponse<GroupInvitationResponse>> {
        return ApiResponse.ok(
            groupService.getInvitationCode(
                jwt.requireUserId(),
                groupId,
            ),
        )
    }

    @Operation(
        summary = "초대 코드로 가입 전 모임 정보 조회 API",
        description = "모임 이름, 모임장 닉네임, 인원과 내 참여 여부를 조회합니다. 자리는 예약되지 않으며 만석이어도 200과 isFull=true를 반환합니다.",
    )
    @PostMapping("/invitations/check")
    fun getInvitationPreview(
        @AuthenticationPrincipal jwt: Jwt,
        @Valid @RequestBody request: InviteCodeRequest,
    ): ResponseEntity<ApiResponse<GroupPreviewResponse>> {
        return ApiResponse.ok(
            groupService.getInvitationPreview(
                jwt.requireUserId(),
                request.toCommand().inviteCode,
            ),
        )
    }

    @Operation(
        summary = "초대 코드로 모임 가입 API",
        description = "가입 버튼을 누른 시점의 코드와 정원을 다시 확인합니다. 만석이면 409 GROUP_FULL, 이미 참여 중이면 200과 기존 참여 정보를 반환합니다.",
    )
    @PostMapping("/join")
    fun joinGroup(
        @AuthenticationPrincipal jwt: Jwt,
        @Valid @RequestBody request: InviteCodeRequest,
    ): ResponseEntity<ApiResponse<GroupJoinedResponse>> {
        return ApiResponse.ok(
            membershipService.join(
                jwt.requireUserId(),
                request.toCommand().inviteCode,
            ),
        )
    }
}
