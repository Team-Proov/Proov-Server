package proov.domain.group.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.dto.command.CreateGroupCommand
import proov.domain.group.dto.command.InviteCodeCommand
import proov.domain.group.dto.response.GroupCreatedResponse
import proov.domain.group.dto.response.GroupInvitationResponse
import proov.domain.group.dto.response.GroupJoinedResponse
import proov.domain.group.dto.response.GroupPreviewResponse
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

    // 코드 입력 다음 화면에 필요한 모임 정보만 읽는다. 이 단계에서는 참여를 저장하거나 자리를 예약하지 않는다.
    // 정원이 찬 모임도 200과 isFull=true로 반환해 앱이 가입 불가 화면을 표시할 수 있게 한다.
    @Transactional(
        readOnly = true,
        isolation = Isolation.REPEATABLE_READ,
    )
    fun getInvitationPreview(
        userId: String,
        command: InviteCodeCommand,
    ): GroupPreviewResponse {
        val preview = groupRepository.findInvitationPreview(command.inviteCode, userId, GroupMemberRole.OWNER)
            ?: throw CustomException(ErrorCode.GROUP_NOT_FOUND)
        val group = preview.targetGroup
        if (group.endedAt != null) {
            throw CustomException(ErrorCode.GROUP_CLOSED)
        }

        // 모임장 참여가 사라진 모임에서는 앱이 가입을 안내하지 않도록 종료 응답을 준다.
        val ownerNickname = preview.ownerNickname ?: throw CustomException(ErrorCode.GROUP_CLOSED)

        // 초대 코드를 확인한 같은 시점의 모임 대표 사진만 가입 전에 공개한다.
        val coverPhoto = photoAttachmentService.readByTargets(
            PhotoTargetType.ROOM_COVER,
            listOf(group.id),
        )[group.id]?.singleOrNull()

        return GroupPreviewResponse.from(
            group,
            ownerNickname,
            preview.memberCount,
            preview.joined,
            coverPhoto,
        )
    }

    // 미리보기 뒤 가입 버튼을 눌렀을 때만 참여를 저장한다. 그 사이 정원이나 코드가 바뀔 수 있어 다시 확인한다.
    @Transactional
    fun join(
        userId: String,
        command: InviteCodeCommand,
    ): GroupJoinedResponse {
        userRepository.findByIdForUpdate(userId) ?: throw CustomException(ErrorCode.UNAUTHORIZED)

        // 같은 모임의 가입과 탈퇴 정리를 직렬화해 마지막 자리에 여러 회원이 들어가지 못하게 한다.
        val group = groupRepository.findLockedByInviteCode(command.inviteCode)
            ?: throw CustomException(ErrorCode.GROUP_NOT_FOUND)
        if (group.endedAt != null) {
            throw CustomException(ErrorCode.GROUP_CLOSED)
        }

        // 이미 참여한 요청은 새 참여를 만들지 않고 기존 결과를 반환한다. 정원이 찼어도 재시도할 수 있다.
        val existingMember = memberRepository.findByGroupIdAndUserId(group.id, userId)
        if (existingMember != null) {
            return GroupJoinedResponse.from(existingMember)
        }

        // 미리보기 이후 마지막 자리가 찼다면 참여를 저장하기 전에 거절한다.
        if (memberRepository.countByGroupId(group.id) >= group.capacity) {
            throw CustomException(ErrorCode.GROUP_FULL)
        }

        val joinedMember = memberRepository.save(
            GroupMember.create(group.id, userId),
        )

        return GroupJoinedResponse.from(joinedMember)
    }
}
