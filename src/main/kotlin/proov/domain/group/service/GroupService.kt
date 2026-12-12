package proov.domain.group.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.dto.command.CreateGroupCommand
import proov.domain.group.dto.command.GroupInvitationCommand
import proov.domain.group.dto.command.InviteCodeCommand
import proov.domain.group.dto.response.GroupCreatedResponse
import proov.domain.group.dto.response.GroupInvitationInfoResponse
import proov.domain.group.dto.response.GroupInvitationResponse
import proov.domain.group.dto.response.GroupInviteCodeCheckResponse
import proov.domain.group.dto.response.GroupJoinedResponse
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.group.enums.GroupMemberRole
import proov.domain.group.repository.GroupMemberRepository
import proov.domain.group.repository.GroupRepository
import proov.domain.s3.enums.PhotoTargetType
import proov.domain.s3.service.PhotoAttachmentService
import proov.domain.user.repository.UserRepository
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

@Service
class GroupService(
    private val groupRepository: GroupRepository,
    private val codeIssuer: GroupInviteCodeIssuer,
    private val memberRepository: GroupMemberRepository,
    private val userRepository: UserRepository,
    private val photoAttachmentService: PhotoAttachmentService,
) {
    @Transactional
    fun create(
        userId: String,
        command: CreateGroupCommand,
    ): GroupCreatedResponse {
        // 탈퇴와 같은 회원 잠금 순서를 사용해 탈퇴한 회원의 모임이 뒤늦게 생기지 않게 한다.
        userRepository.findByIdForUpdate(userId) ?: throw CustomException(ErrorCode.UNAUTHORIZED)

        val inviteCode = codeIssuer.issueUnusedCode() ?: throw CustomException(ErrorCode.GROUP_CREATION_UNAVAILABLE)
        val group = groupRepository.save(
            Group.create(command.name, inviteCode, command.capacity),
        )
        memberRepository.save(
            GroupMember.create(group.id, userId, GroupMemberRole.OWNER),
        )

        // 생성과 첨부를 함께 커밋해 다른 회원의 사진이나 만료된 사진이면 모임도 남기지 않는다.
        command.coverPhotoId?.let { photoId ->
            photoAttachmentService.attach(userId, photoId, PhotoTargetType.ROOM_COVER, group.id)
        }

        return GroupCreatedResponse.from(group)
    }

    // 현재 참여자가 다른 회원에게 공유할 초대 코드 한 개를 조회한다. 초대나 참여 이력을 만들지 않는다.
    @Transactional(readOnly = true)
    fun getInvitationCode(
        userId: String,
        groupId: String,
    ): GroupInvitationResponse {
        val group = groupRepository.findById(groupId).orElseThrow { CustomException(ErrorCode.GROUP_NOT_FOUND) }
        if (group.endedAt != null) {
            throw CustomException(ErrorCode.GROUP_CLOSED)
        }
        // 공유 화면에서는 모임장을 포함해 현재 참여 중인 회원에게만 코드를 보여 준다.
        if (memberRepository.findByGroupIdAndUserId(groupId, userId) == null) {
            throw CustomException(ErrorCode.GROUP_ACCESS_DENIED)
        }

        return GroupInvitationResponse.from(group)
    }

    // 코드 입력 완료 시 일치하는 모임만 식별한다. 모임 정보 조회·자리 예약·참여 저장은 하지 않는다.
    @Transactional(readOnly = true)
    fun checkInviteCode(
        command: InviteCodeCommand,
    ): GroupInviteCodeCheckResponse {
        val group = groupRepository.findByInviteCode(command.inviteCode)
            ?: throw CustomException(ErrorCode.GROUP_INVITE_CODE_NOT_FOUND)

        // 종료된 모임의 코드는 새 회원의 입장을 안내하는 데 사용할 수 없다.
        if (group.endedAt != null) {
            throw CustomException(ErrorCode.GROUP_CLOSED)
        }

        return GroupInviteCodeCheckResponse.from(group)
    }

    // 입장 전이나 만석 응답 뒤에 최신 모임 정보를 다시 읽는다. 인원과 내 참여 여부는 같은 쿼리에서 집계한다.
    // 만석은 정상 조회 결과이며, 종료·코드 변경은 별도 결과 코드로 구분한다. 자리는 예약하지 않는다.
    @Transactional(
        readOnly = true,
        isolation = Isolation.REPEATABLE_READ,
    )
    fun getInvitationInfo(
        userId: String,
        command: GroupInvitationCommand,
    ): GroupInvitationInfoResponse {
        val info = groupRepository.findInvitationInfo(command.groupId, userId, GroupMemberRole.OWNER)
            ?: throw CustomException(ErrorCode.GROUP_NOT_FOUND)
        val group = info.targetGroup

        // 이미 종료된 모임은 현재 코드가 맞더라도 새 회원의 입장을 안내하지 않는다.
        if (group.endedAt != null) {
            throw CustomException(ErrorCode.GROUP_CLOSED)
        }

        // 조회 당시의 모임을 고정해, 코드가 교체됐을 때 다른 모임 정보로 바뀌지 않게 한다.
        if (group.inviteCode != command.inviteCode) {
            throw CustomException(ErrorCode.GROUP_INVITE_CODE_CHANGED)
        }

        // 유효한 모임장 정보가 없는 초대는 제공하지 않는다. 종료 시각이 없는 상태를 종료로 단정하지 않는다.
        val ownerNickname = info.ownerNickname ?: throw CustomException(ErrorCode.GROUP_NOT_FOUND)

        // 유효한 ID·코드·모임 상태를 확인한 후, 모임 정보와 같은 스냅샷의 대표 사진에만 조회 URL을 발급한다.
        val coverPhoto = photoAttachmentService.readByTargets(
            PhotoTargetType.ROOM_COVER,
            listOf(group.id),
        )[group.id]?.singleOrNull()

        return GroupInvitationInfoResponse.from(
            group,
            ownerNickname,
            info.memberCount,
            info.joined,
            coverPhoto,
        )
    }

    // 입장 버튼을 눌렀을 때만 참여를 저장한다. 이전 조회 결과를 믿지 않고 현재 모임 상태를 다시 확인한다.
    @Transactional
    fun join(
        userId: String,
        command: GroupInvitationCommand,
    ): GroupJoinedResponse {
        userRepository.findByIdForUpdate(userId) ?: throw CustomException(ErrorCode.UNAUTHORIZED)

        // 회원 1행 다음 해당 모임 1행에 쓰기 잠금을 잡는다. 커밋·롤백 때 풀리며 코드·정원 변경도 같은 행과 경합한다.
        // 코드로 다시 모임을 찾지 않고 최초 확인한 ID를 사용해야 코드 변경과 모임 종료를 구분할 수 있다.
        val group = groupRepository.findLockedById(command.groupId)
            ?: throw CustomException(ErrorCode.GROUP_NOT_FOUND)

        // 입장 성공 뒤 응답을 놓쳐 재요청한 회원은 기존 참여를 돌려받는다. 코드 변경·만석·종료 뒤에도 중복 저장하지 않는다.
        val existingMember = memberRepository.findByGroupIdAndUserId(group.id, userId)
        if (existingMember != null) {
            return GroupJoinedResponse.from(existingMember)
        }

        // 신규 참여는 모임 종료를 가장 먼저 확인한다. 코드도 바뀌었다면 종료 상태를 우선 안내한다.
        if (group.endedAt != null) {
            throw CustomException(ErrorCode.GROUP_CLOSED)
        }

        // 확인 이후 코드가 교체됐다면 새 코드를 요구한다. 정원이 남아 있어도 예전 코드로 새 참여를 만들지 않는다.
        if (group.inviteCode != command.inviteCode) {
            throw CustomException(ErrorCode.GROUP_INVITE_CODE_CHANGED)
        }

        // 그 사이 마지막 자리가 찼거나 모임장이 정원을 줄였다면 참여를 저장하기 전에 거절한다.
        if (memberRepository.countByGroupId(group.id) >= group.capacity) {
            throw CustomException(ErrorCode.GROUP_FULL)
        }

        val joinedMember = memberRepository.save(
            GroupMember.create(group.id, userId),
        )

        return GroupJoinedResponse.from(joinedMember)
    }
}
