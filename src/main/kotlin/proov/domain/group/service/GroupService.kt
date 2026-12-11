package proov.domain.group.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.dto.command.CreateGroupCommand
import proov.domain.group.dto.response.GroupCreatedResponse
import proov.domain.group.dto.response.GroupInvitationResponse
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
        val group = groupRepository.saveAndFlush(
            Group.create(command.name, inviteCode, command.capacity),
        )
        val owner = memberRepository.saveAndFlush(
            GroupMember.create(group.id, userId, GroupMemberRole.OWNER),
        )

        // 생성과 첨부를 함께 커밋해 다른 회원의 사진이나 만료된 사진이면 모임도 남기지 않는다.
        command.coverPhotoId?.let { photoId ->
            photoAttachmentService.attach(userId, photoId, PhotoTargetType.ROOM_COVER, group.id)
        }

        return GroupCreatedResponse.from(group, owner)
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
        inviteCode: String,
    ): GroupPreviewResponse {
        val preview = groupRepository.findInvitationPreview(inviteCode, userId, GroupMemberRole.OWNER)
            ?: throw CustomException(ErrorCode.GROUP_NOT_FOUND)
        val group = preview.targetGroup
        if (group.endedAt != null) {
            throw CustomException(ErrorCode.GROUP_CLOSED)
        }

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
}
