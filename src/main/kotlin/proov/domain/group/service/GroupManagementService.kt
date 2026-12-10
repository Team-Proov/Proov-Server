package proov.domain.group.service

import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.dto.response.GroupLeavePreviewResponse
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.group.enums.GroupMemberRole
import proov.domain.group.event.GroupMemberRecordsRemoved
import proov.domain.group.model.GroupCoverPhotoChange
import proov.domain.group.repository.GroupMemberRepository
import proov.domain.group.repository.GroupRepository
import proov.domain.s3.enums.PhotoTargetType
import proov.domain.s3.service.PhotoAttachmentService
import proov.domain.user.repository.UserRepository
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock

// 가입과 같은 모임 행을 먼저 잠가 참여자 수, 권한, 종료 여부를 한 트랜잭션에서 결정한다.
@Service
class GroupManagementService(
    private val groupRepository: GroupRepository,
    private val codeIssuer: GroupInviteCodeIssuer,
    private val memberRepository: GroupMemberRepository,
    private val clock: Clock,
    private val photoAttachmentService: PhotoAttachmentService,
    private val userRepository: UserRepository,
    private val events: ApplicationEventPublisher,
) {
    @Transactional
    fun updateGroup(
        groupId: String,
        userId: String,
        name: String,
        capacity: Int,
        coverPhoto: GroupCoverPhotoChange? = null,
    ) {
        // 소유 사진을 정리하는 회원탈퇴와 같은 순서로 회원, 모임, 사진을 잠근다.
        if (coverPhoto != null) {
            userRepository.findByIdForUpdate(userId) ?: throw CustomException(ErrorCode.UNAUTHORIZED)
        }
        val group = lockOwnedGroup(groupId, userId)
        requireOpen(group)

        if (capacity < memberRepository.countByGroupId(groupId)) {
            throw CustomException(ErrorCode.GROUP_CAPACITY_BELOW_MEMBER_COUNT)
        }

        group.updateInformation(name, capacity)

        // 방장 권한을 확인한 모임 행을 잠근 동안만 교체한다. 사진 연결 실패 시 이름과 정원도 롤백된다.
        if (coverPhoto != null) {
            val photoId = coverPhoto.photoId
            if (photoId == null) {
                photoAttachmentService.detachAll(PhotoTargetType.ROOM_COVER, groupId)
            } else {
                photoAttachmentService.replaceSingle(userId, photoId, PhotoTargetType.ROOM_COVER, groupId)
            }
        }
    }

    @Transactional
    fun endGroup(
        groupId: String,
        userId: String,
    ) {
        val group = lockOwnedGroup(groupId, userId)
        group.markAsEnded(clock.instant())
    }

    @Transactional
    fun expelMember(
        groupId: String,
        userId: String,
        memberId: String,
    ) {
        val group = lockOwnedGroup(groupId, userId)
        requireOpen(group)

        // 상세 화면에서 선택한 참여가 아직 같은 모임에 있는지 확인한다. 모임장은 내보낼 수 없다.
        val target = memberRepository.findByGroupIdAndId(groupId, memberId)
            ?: throw CustomException(ErrorCode.RESOURCE_NOT_FOUND)
        if (target.role == GroupMemberRole.OWNER) {
            throw CustomException(ErrorCode.GROUP_OWNER_CANNOT_LEAVE)
        }

        // 가입도 같은 모임 행을 잠근다. 내보내기와 코드 교체가 커밋되면 이전 코드는 누구에게도 유효하지 않다.
        codeIssuer.replaceInviteCode(group)
        removeMemberRecords(target)
        memberRepository.expelMember(target.id)
    }

    @Transactional(
        readOnly = true,
        isolation = Isolation.REPEATABLE_READ,
    )
    fun previewLeave(
        groupId: String,
        userId: String,
    ): GroupLeavePreviewResponse {
        val group = groupRepository.findById(groupId).orElseThrow { CustomException(ErrorCode.GROUP_NOT_FOUND) }
        val member = requireLeavingMember(group, userId)

        return memberRepository.countLeaveRecords(groupId, member.id, userId)
    }

    @Transactional
    fun leaveGroup(
        groupId: String,
        userId: String,
    ) {
        val group = lockGroup(groupId)
        val member = requireLeavingMember(group, userId)
        removeMemberRecords(member)
        memberRepository.delete(member)
    }

    // 기록을 숨긴 트랜잭션에서 연결된 사진도 함께 정리할 수 있도록 참여 ID를 전달한다.
    private fun removeMemberRecords(
        member: GroupMember,
    ) {
        if (!memberRepository.lockAllMemberPromises(member.id)) {
            throw CustomException(ErrorCode.GROUP_MEMBER_RECORDS_BUSY)
        }

        memberRepository.deleteSentCheers(member.groupId, member.userId)
        memberRepository.deleteMemberRecords(member.id)
        events.publishEvent(GroupMemberRecordsRemoved(member.id))
    }

    private fun requireLeavingMember(
        group: Group,
        userId: String,
    ): GroupMember {
        val member = requireMembership(group.id, userId)
        requireOpen(group)
        if (member.role == GroupMemberRole.OWNER) {
            throw CustomException(ErrorCode.GROUP_OWNER_CANNOT_LEAVE)
        }

        return member
    }

    private fun lockOwnedGroup(
        groupId: String,
        userId: String,
    ): Group {
        val group = lockGroup(groupId)
        if (requireMembership(groupId, userId).role != GroupMemberRole.OWNER) {
            throw CustomException(ErrorCode.GROUP_OWNER_REQUIRED)
        }

        return group
    }

    private fun lockGroup(
        groupId: String,
    ): Group {
        return groupRepository.findByIdForUpdate(groupId) ?: throw CustomException(ErrorCode.GROUP_NOT_FOUND)
    }

    private fun requireMembership(
        groupId: String,
        userId: String,
    ): GroupMember {
        return memberRepository.findByGroupIdAndUserId(groupId, userId)
            ?: throw CustomException(ErrorCode.GROUP_ACCESS_DENIED)
    }

    private fun requireOpen(
        group: Group,
    ) {
        if (group.endedAt != null) {
            throw CustomException(ErrorCode.GROUP_CLOSED)
        }
    }
}
