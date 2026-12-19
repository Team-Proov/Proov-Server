package proov.domain.group.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import proov.domain.group.dto.request.CreateGroupRequest
import proov.domain.group.dto.request.GetGroupVerificationsRequest
import proov.domain.group.dto.request.GetInviteCodeInfoRequest
import proov.domain.group.dto.request.JoinGroupRequest
import proov.domain.group.dto.request.UpdateGroupRequest
import proov.domain.group.dto.response.GroupCreatedResponse
import proov.domain.group.dto.response.GroupDetailResponse
import proov.domain.group.dto.response.GroupListResponse
import proov.domain.group.dto.response.GroupMemberExpelledResponse
import proov.domain.group.dto.response.GroupMemberRecordCountsResponse
import proov.domain.group.dto.response.GroupUpdatedResponse
import proov.domain.group.dto.response.GroupVerificationListResponse
import proov.domain.group.dto.response.InviteCodeInfoResponse
import proov.domain.group.dto.response.InviteCodeResponse
import proov.domain.group.dto.response.JoinedGroupResponse
import proov.domain.group.enums.GroupStatus
import proov.domain.group.facade.GroupFacade
import proov.global.common.response.ApiResponse

// Security가 Authorization 헤더의 Access Token을 검증한 뒤 JWT의 sub에서 회원 ID만 주입한다.
@Tag(
    name = "Group",
    description = "모임 API",
)
@RestController
@RequestMapping("/api/v1/groups")
class GroupController(
    private val groupFacade: GroupFacade,
) {
    @Operation(
        summary = "모임 생성 API",
        description = "모임을 만들고 요청한 회원을 모임장으로 등록합니다. 생성 완료 화면에서 사용할 모임 ID, 정리된 이름과 초대 코드를 반환합니다. 모임장도 정원에 포함됩니다.",
    )
    @PostMapping
    fun createGroup(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @Valid @RequestBody request: CreateGroupRequest,
    ): ResponseEntity<ApiResponse<GroupCreatedResponse>> {
        val createGroupCommand = request.toCommand()

        return ApiResponse.created(groupFacade.createGroup(userId, createGroupCommand))
    }

    @Operation(
        summary = "초대 코드로 모임 정보 조회 API",
        description = "코드 입력 후 표시할 모임 이름, 모임장 닉네임, 인원, 정원, 내 참여 여부를 한 번에 반환합니다. 이 조회로 참여를 저장하지 않습니다.",
    )
    @PostMapping("/invitations")
    fun getInviteCodeInfo(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @Valid @RequestBody request: GetInviteCodeInfoRequest,
    ): ResponseEntity<ApiResponse<InviteCodeInfoResponse>> {
        val getInviteCodeInfoCommand = request.toCommand()

        return ApiResponse.ok(groupFacade.getInviteCodeInfo(userId, getInviteCodeInfoCommand))
    }

    @Operation(
        summary = "모임 입장 API",
        description = "입장에 성공하면 200과 groupId를 반환합니다. 만석, 코드 변경, 모임 종료는 기존 공통 오류 응답의 409와 각각 GROUP_CAPACITY_REACHED, INVITE_CODE_CHANGED, GROUP_ENDED로 구분합니다. 세 오류 모두 같은 data.groupInfo로 현재 카드를 갱신할 수 있습니다. 이미 참여 중이면 중복 저장하지 않습니다.",
    )
    @PostMapping("/{groupId}/members")
    fun joinGroup(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable groupId: String,
        @Valid @RequestBody request: JoinGroupRequest,
    ): ResponseEntity<ApiResponse<JoinedGroupResponse>> {
        val joinGroupCommand = request.toCommand(groupId)

        return ApiResponse.ok(groupFacade.joinGroup(userId, joinGroupCommand))
    }

    @Operation(
        summary = "내 모임 목록 조회 API",
        description = "현재 참여 중인 모임을 모두 반환합니다. ONGOING은 참여 최신순, ENDED는 종료 최신순이며 기본값은 ONGOING입니다.",
    )
    @GetMapping
    fun getMyGroups(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @RequestParam(defaultValue = "ONGOING") status: GroupStatus,
    ): ResponseEntity<ApiResponse<GroupListResponse>> {
        return ApiResponse.ok(groupFacade.getMyGroups(userId, status))
    }

    @Operation(
        summary = "모임 상세 조회 API",
        description = "현재 참여자에게 모임 정보, 멤버, 공약과 오늘의 인증 첫 페이지를 반환합니다. 종료된 모임도 조회할 수 있습니다.",
    )
    @GetMapping("/{groupId}")
    fun getGroupDetail(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable groupId: String,
    ): ResponseEntity<ApiResponse<GroupDetailResponse>> {
        return ApiResponse.ok(groupFacade.getGroupDetail(userId, groupId))
    }

    @Operation(
        summary = "모임 초대 코드 조회 API",
        description = "현재 참여자가 진행 중인 모임의 초대 코드를 조회합니다. 종료된 모임은 GROUP_ENDED로 응답합니다.",
    )
    @GetMapping("/{groupId}/invite-code")
    fun getInviteCode(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable groupId: String,
    ): ResponseEntity<ApiResponse<InviteCodeResponse>> {
        return ApiResponse.ok(groupFacade.getInviteCode(userId, groupId))
    }

    @Operation(
        summary = "모임 초대 코드 재발급 API",
        description = "모임장이 진행 중인 모임의 초대 코드를 새로 발급합니다. 이전 코드로는 더 이상 입장할 수 없습니다.",
    )
    @PostMapping("/{groupId}/invite-code")
    fun reissueInviteCode(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable groupId: String,
    ): ResponseEntity<ApiResponse<InviteCodeResponse>> {
        return ApiResponse.ok(groupFacade.reissueInviteCode(userId, groupId))
    }

    @Operation(
        summary = "모임 오늘의 인증 조회 API",
        description = "조회한 회원 시간대의 오늘 등록된 인증을 ID 최신순으로 읽습니다. 모임 상세의 nextTodayVerificationsCursor를 cursor로 보내 이어 읽을 수 있습니다.",
    )
    @GetMapping("/{groupId}/verifications")
    fun getTodayVerifications(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable groupId: String,
        @Valid request: GetGroupVerificationsRequest,
    ): ResponseEntity<ApiResponse<GroupVerificationListResponse>> {
        val getGroupVerificationsCommand = request.toCommand(groupId)

        return ApiResponse.ok(groupFacade.getTodayVerifications(userId, getGroupVerificationsCommand))
    }

    @Operation(
        summary = "모임 정보 수정 API",
        description = "모임장이 진행 중인 모임의 이름과 정원을 수정합니다. 정원은 모임장을 포함한 현재 인원보다 작게 줄일 수 없습니다. 정리해 저장한 이름과 정원을 반환합니다.",
    )
    @PutMapping("/{groupId}")
    fun updateGroup(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable groupId: String,
        @Valid @RequestBody request: UpdateGroupRequest,
    ): ResponseEntity<ApiResponse<GroupUpdatedResponse>> {
        val updateGroupCommand = request.toCommand(groupId)

        return ApiResponse.ok(groupFacade.updateGroup(userId, updateGroupCommand))
    }

    @Operation(
        summary = "모임 종료 API",
        description = "모임장이 모임을 종료합니다. 이미 종료된 모임에 다시 요청해도 200이며 최초 종료 시각을 유지합니다. 참여와 공약, 인증은 기록 조회를 위해 그대로 둡니다.",
    )
    @PostMapping("/{groupId}/end")
    fun endGroup(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable groupId: String,
    ): ResponseEntity<ApiResponse<Unit>> {
        groupFacade.endGroup(userId, groupId)

        return ApiResponse.ok()
    }

    @Operation(
        summary = "모임 참여자 내보내기 API",
        description = "모임장이 진행 중인 모임의 참여자를 내보냅니다. 그 참여자가 이 모임에 남긴 공약과 인증, 주고받은 응원을 삭제하고 초대 코드를 교체해 새 코드를 반환합니다. 내보낸 회원이 새 코드로 다시 입장해도 이전 기록은 복원되지 않습니다.",
    )
    @DeleteMapping("/{groupId}/members/{groupMemberId}")
    fun expelGroupMember(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable groupId: String,
        @PathVariable groupMemberId: String,
    ): ResponseEntity<ApiResponse<GroupMemberExpelledResponse>> {
        return ApiResponse.ok(groupFacade.expelGroupMember(userId, groupId, groupMemberId))
    }

    @Operation(
        summary = "모임 나가기 미리보기 API",
        description = "모임장이 아닌 참여자가 나가기를 확인하기 전에, 나가면 사라질 내 공약과 인증 수, 받은 응원과 보낸 응원 수를 반환합니다. 이 조회로 기록을 바꾸지 않습니다.",
    )
    @GetMapping("/{groupId}/members/me/record-counts")
    fun getGroupMemberRecordCounts(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable groupId: String,
    ): ResponseEntity<ApiResponse<GroupMemberRecordCountsResponse>> {
        return ApiResponse.ok(groupFacade.getGroupMemberRecordCounts(userId, groupId))
    }

    @Operation(
        summary = "모임 나가기 API",
        description = "모임장이 아닌 참여자가 진행 중인 모임에서 나갑니다. 이 모임에 남긴 내 공약과 인증, 주고받은 응원을 삭제하며 초대 코드는 유지합니다. 같은 코드로 다시 입장해도 이전 기록은 복원되지 않습니다.",
    )
    @DeleteMapping("/{groupId}/members/me")
    fun leaveGroup(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable groupId: String,
    ): ResponseEntity<ApiResponse<Unit>> {
        groupFacade.leaveGroup(userId, groupId)

        return ApiResponse.ok()
    }
}
