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
import proov.domain.group.facade.GroupFacade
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
    private val groupFacade: GroupFacade,

    private val groupService: GroupService,

    private val membershipService: GroupMembershipService,
) {
    @Operation(summary = "모임 생성 API")
    @PostMapping
    fun createGroup(
        @AuthenticationPrincipal jwt: Jwt,
        @Valid @RequestBody request: CreateGroupRequest,
    ): ResponseEntity<ApiResponse<GroupCreatedResponse>> {
        return ApiResponse.created(
            groupFacade.create(
                jwt.requireUserId(),
                request.toCommand(),
            ),
        )
    }

    @Operation(summary = "참여 중인 모임의 초대 코드 조회 API")
    @GetMapping("/{groupId}/invitations")
    fun getInvitationCode(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable @Pattern(regexp = TsidFormat.PATTERN) groupId: String,
    ): ResponseEntity<ApiResponse<GroupInvitationResponse>> {
        return ApiResponse.ok(
            groupService.invitation(
                jwt.requireUserId(),
                groupId,
            ),
        )
    }

    @Operation(summary = "초대 코드로 모임 확인 API")
    @PostMapping("/invitations/check")
    fun checkInvitation(
        @AuthenticationPrincipal jwt: Jwt,
        @Valid @RequestBody request: InviteCodeRequest,
    ): ResponseEntity<ApiResponse<GroupPreviewResponse>> {
        return ApiResponse.ok(
            groupService.preview(
                jwt.requireUserId(),
                request.toCommand().inviteCode,
            ),
        )
    }

    @Operation(summary = "초대 코드로 모임 가입 API")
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
