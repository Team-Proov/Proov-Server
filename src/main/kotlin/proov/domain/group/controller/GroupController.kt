package proov.domain.group.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import proov.domain.group.dto.request.CreateGroupRequest
import proov.domain.group.dto.request.GetInviteCodeInfoRequest
import proov.domain.group.dto.request.JoinGroupRequest
import proov.domain.group.dto.response.GroupCreatedResponse
import proov.domain.group.dto.response.JoinedGroupResponse
import proov.domain.group.dto.response.InviteCodeInfoResponse
import proov.domain.group.facade.GroupFacade
import proov.global.common.response.ApiResponse

// Security가 Authorization 헤더의 Access Token을 검증한 뒤 JWT의 sub에서 회원 ID만 주입한다.
@Tag(
    name = "Group",
    description = "모임 생성과 초대 및 참여",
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
}
