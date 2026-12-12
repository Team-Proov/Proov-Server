package proov.domain.group.controller

import io.hypersistence.tsid.TSID
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import proov.domain.group.dto.request.CreateGroupRequest
import proov.domain.group.dto.request.InviteCodeRequest
import proov.domain.group.dto.response.GroupCreatedResponse
import proov.domain.group.dto.response.GroupInvitationInfoResponse
import proov.domain.group.dto.response.GroupInvitationResponse
import proov.domain.group.dto.response.GroupInviteCodeCheckResponse
import proov.domain.group.dto.response.GroupJoinedResponse
import proov.domain.group.service.GroupService
import proov.global.common.response.ApiResponse
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

@Tag(
    name = "Group",
    description = "모임 생성과 초대 및 참여",
)
@RestController
@RequestMapping("/api/v1/groups")
class GroupController(
    private val groupService: GroupService,
) {
    @Operation(
        summary = "모임 생성 API",
        description = "모임을 만들고 요청한 회원을 모임장으로 등록합니다. 모임장도 정원에 포함됩니다.",
    )
    @PostMapping
    fun createGroup(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @Valid @RequestBody request: CreateGroupRequest,
    ): ResponseEntity<ApiResponse<GroupCreatedResponse>> {
        val command = request.toCommand()

        return ApiResponse.created(groupService.create(userId, command))
    }

    @Operation(
        summary = "참여 중인 모임의 초대 코드 조회 API",
        description = "모임장과 현재 참여자는 진행 중인 모임의 초대 코드를 조회하여 공유할 수 있습니다.",
    )
    @GetMapping("/{groupId}/invitation-code")
    fun getInvitationCode(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable groupId: String,
    ): ResponseEntity<ApiResponse<GroupInvitationResponse>> {
        // 잘못된 모임 ID는 조회하지 않고 입력 오류로 응답한다.
        if (!TSID.isValid(groupId)) {
            throw CustomException(ErrorCode.INVALID_INPUT)
        }

        return ApiResponse.ok(groupService.getInvitationCode(userId, groupId))
    }

    @Operation(
        summary = "초대 코드 확인 API",
        description = "입력한 코드가 가리키는 진행 중인 모임의 ID만 반환합니다. 정보를 조회하거나 참여를 저장하지 않습니다.",
    )
    @PostMapping("/invitations")
    fun checkInviteCode(
        @Valid @RequestBody request: InviteCodeRequest,
    ): ResponseEntity<ApiResponse<GroupInviteCodeCheckResponse>> {
        val command = request.toCommand()

        return ApiResponse.ok(groupService.checkInviteCode(command))
    }

    @Operation(
        summary = "초대받은 모임 정보 조회 API",
        description = "확인한 모임 ID와 코드로 최신 이름·대표 사진·인원·정원·내 참여 여부를 읽습니다. 만석도 200이며 자리를 예약하거나 참여를 저장하지 않습니다.",
    )
    @PostMapping("/{groupId}/invitations")
    fun getInvitationInfo(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable groupId: String,
        @Valid @RequestBody request: InviteCodeRequest,
    ): ResponseEntity<ApiResponse<GroupInvitationInfoResponse>> {
        val command = request.toGroupCommand(groupId)

        return ApiResponse.ok(groupService.getInvitationInfo(userId, command))
    }

    @Operation(
        summary = "모임 입장 API",
        description = "입장 시점에 모임 ID·종료 여부·코드·정원을 재검증합니다. 만석은 GROUP_FULL, 코드 변경은 GROUP_INVITE_CODE_CHANGED, 종료는 GROUP_CLOSED입니다. 이미 참여 중이면 기존 참여를 반환합니다.",
    )
    @PostMapping("/{groupId}/members")
    fun joinGroup(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable groupId: String,
        @Valid @RequestBody request: InviteCodeRequest,
    ): ResponseEntity<ApiResponse<GroupJoinedResponse>> {
        val command = request.toGroupCommand(groupId)

        return ApiResponse.ok(groupService.join(userId, command))
    }
}
