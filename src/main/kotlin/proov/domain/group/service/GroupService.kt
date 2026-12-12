package proov.domain.group.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.dto.command.CreateGroupCommand
import proov.domain.group.dto.command.GetInviteCodeInfoCommand
import proov.domain.group.dto.command.JoinGroupCommand
import proov.domain.group.dto.response.GroupCreatedResponse
import proov.domain.group.dto.response.GroupJoinRejectedResponse
import proov.domain.group.dto.response.InviteCodeInfoResponse
import proov.domain.group.dto.response.JoinedGroupResponse
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.group.enums.GroupMemberRole
import proov.domain.group.repository.GroupMemberRepository
import proov.domain.group.repository.GroupRepository
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

// TODO: 회원탈퇴 API에서 모임 참여 정리와 모임장이 소유한 모임의 종료 처리를 연동한다.
@Service
class GroupService(
    private val groupRepository: GroupRepository,
    private val inviteCodeService: InviteCodeService,
    private val groupMemberRepository: GroupMemberRepository,
) {
    // 기본 REQUIRED 전파로 파사드 트랜잭션에 참여해 모임, 모임장 참여와 코드 이력을 함께 저장한다.
    @Transactional
    fun create(
        userId: String,
        command: CreateGroupCommand,
    ): GroupCreatedResponse {
        val inviteCode = inviteCodeService.issueUniqueCode()
        val group = groupRepository.save(
            Group.create(command.name, inviteCode, command.capacity),
        )
        groupMemberRepository.save(
            GroupMember.create(group.id, userId, GroupMemberRole.OWNER),
        )

        return GroupCreatedResponse.from(group)
    }

    // 유효한 형식의 코드로 모임 정보와 인원, 내 참여 여부를 한 쿼리에서 읽는다.
    // 조회 결과는 현재 시점의 정보일 뿐이며 실제 입장에서 다시 검사한다.
    fun getInviteCodeInfo(
        userId: String,
        command: GetInviteCodeInfoCommand,
    ): InviteCodeInfoResponse {
        val inviteCodeInfo = groupRepository.findInviteCodeInfoByCode(command.inviteCode, userId, GroupMemberRole.OWNER)
            ?: throw CustomException(ErrorCode.INVITE_CODE_NOT_FOUND)

        // 종료된 모임은 신규 입장 화면으로 안내하지 않는다.
        if (inviteCodeInfo.targetGroup.endedAt != null) {
            throw CustomException(ErrorCode.INVITE_CODE_NOT_FOUND)
        }

        return InviteCodeInfoResponse.from(inviteCodeInfo)
    }

    // 입장 버튼을 눌렀을 때만 참여를 저장한다. 이전 조회 결과를 믿지 않고 현재 모임 상태를 다시 확인한다.
    @Transactional
    fun join(
        userId: String,
        command: JoinGroupCommand,
    ): JoinedGroupResponse {
        // 해당 모임 1행에만 쓰기 잠금을 잡는다. 다른 입장과 정원 변경, 코드 교체, 종료가 같은 행에서 차례를 기다린다.
        // 현재 상태 확인부터 참여 저장까지 잠금을 유지하고 커밋이나 롤백 시 해제한다.
        // 코드로 다시 모임을 찾지 않고 최초 확인한 ID를 사용해야 코드 변경과 모임 종료를 구분할 수 있다.
        val group = groupRepository.findLockedById(command.groupId)
            ?: throw CustomException(ErrorCode.GROUP_NOT_FOUND)

        // 입장 성공 뒤 응답을 놓친 재요청은 기존 모임 ID를 반환한다. 코드 변경, 만석, 종료 뒤에도 중복 저장하지 않는다.
        if (groupMemberRepository.existsByGroupIdAndUserId(group.id, userId)) {
            return JoinedGroupResponse(group.id)
        }

        val inviteCodeInfo = groupRepository.findInviteCodeInfoById(group.id, userId, GroupMemberRole.OWNER)
            ?: throw CustomException(ErrorCode.GROUP_NOT_FOUND)

        // 입장 불가 사유는 종료, 코드 변경, 만석 순서로 판단한다. 여러 조건이 겹치면 앞의 안내를 우선한다.
        val joinErrorCode = when {
            group.endedAt != null -> ErrorCode.GROUP_ENDED
            group.inviteCode != command.inviteCode -> ErrorCode.INVITE_CODE_CHANGED
            inviteCodeInfo.memberCount >= group.capacity -> ErrorCode.GROUP_CAPACITY_REACHED
            else -> null
        }

        // 입장 거절 세 경우 모두 기존 공통 예외 처리에 같은 카드 정보를 전달한다. 새 초대 코드는 공개하지 않는다.
        if (joinErrorCode != null) {
            throw CustomException(joinErrorCode, data = GroupJoinRejectedResponse(InviteCodeInfoResponse.from(inviteCodeInfo)))
        }

        groupMemberRepository.save(
            GroupMember.create(group.id, userId),
        )

        return JoinedGroupResponse(group.id)
    }

    // 모임 한 행을 잠근다. 파사드의 트랜잭션에 참여하므로 참여 확인과 공약 저장이 끝날 때 잠금이 풀린다.
    @Transactional
    fun getByIdForUpdate(
        groupId: String,
    ): Group {
        return groupRepository.findLockedById(groupId) ?: throw CustomException(ErrorCode.GROUP_NOT_FOUND)
    }

    // 생성과 수정은 진행 중인 모임에서만 허용한다. 종료된 모임도 삭제할 수 있어 일반 잠금 조회와 구분한다.
    @Transactional
    fun getOngoingByIdForUpdate(
        groupId: String,
    ): Group {
        val group = getByIdForUpdate(groupId)

        // 모임 종료 상태는 모임 도메인의 공통 오류로 응답한다.
        if (group.endedAt != null) {
            throw CustomException(ErrorCode.GROUP_ENDED)
        }

        return group
    }

    fun getMemberId(
        userId: String,
        groupId: String,
    ): String {
        return groupMemberRepository.findByGroupIdAndUserId(groupId, userId)?.id
            ?: throw CustomException(ErrorCode.FORBIDDEN)
    }

    fun isMember(
        userId: String,
        groupId: String,
    ): Boolean {
        return groupMemberRepository.existsByGroupIdAndUserId(groupId, userId)
    }
}
