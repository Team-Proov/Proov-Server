package proov.domain.group.facade

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.dto.command.CreateGroupCommand
import proov.domain.group.dto.command.GetInviteCodeInfoCommand
import proov.domain.group.dto.command.JoinGroupCommand
import proov.domain.group.dto.response.GroupCreatedResponse
import proov.domain.group.dto.response.JoinedGroupResponse
import proov.domain.group.dto.response.InviteCodeInfoResponse
import proov.domain.group.service.GroupService
import proov.domain.user.service.UserService

// 회원 정책 확인과 모임 처리를 연결한다. 회원 관련 조건이 늘어나도 모임 서비스가 회원 저장소를 직접 다루지 않는다.
@Component
class GroupFacade(
    private val userService: UserService,
    private val groupService: GroupService,
) {
    // 하위 서비스는 기본 REQUIRED 전파로 이 트랜잭션에 참여하며 별도 트랜잭션을 열지 않는다.
    @Transactional
    fun createGroup(
        userId: String,
        command: CreateGroupCommand,
    ): GroupCreatedResponse {
        userService.getById(userId)

        return groupService.create(userId, command)
    }

    fun getInviteCodeInfo(
        userId: String,
        command: GetInviteCodeInfoCommand,
    ): InviteCodeInfoResponse {
        return groupService.getInviteCodeInfo(userId, command)
    }

    // 회원 확인부터 입장 판정과 참여 저장까지 한 트랜잭션으로 묶고, 모임 행 잠금도 이 경계가 끝날 때 해제한다.
    @Transactional
    fun joinGroup(
        userId: String,
        command: JoinGroupCommand,
    ): JoinedGroupResponse {
        userService.getById(userId)

        return groupService.join(userId, command)
    }
}
