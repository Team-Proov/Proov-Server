package proov.domain.group.service

import org.springframework.stereotype.Service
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

    @Transactional(readOnly = true)
    fun invitation(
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

    @Transactional(readOnly = true)
    fun preview(
        userId: String,
        inviteCode: String,
    ): GroupPreviewResponse {
        val preview = groupRepository.findInvitationPreview(inviteCode, userId, GroupMemberRole.OWNER)
            ?: throw CustomException(ErrorCode.GROUP_NOT_FOUND)
        if (preview.targetGroup.endedAt != null) {
            throw CustomException(ErrorCode.GROUP_CLOSED)
        }

        return GroupPreviewResponse.from(
            preview.targetGroup,
            preview.ownerNickname ?: throw CustomException(ErrorCode.GROUP_CLOSED),
            preview.memberCount,
            preview.joined,
        )
    }
}
