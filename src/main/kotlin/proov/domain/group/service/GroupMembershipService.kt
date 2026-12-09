package proov.domain.group.service

import org.springframework.context.event.EventListener
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.dto.response.GroupJoinedResponse
import proov.domain.group.entity.GroupMember
import proov.domain.group.enums.GroupMemberRole
import proov.domain.group.repository.GroupMemberRepository
import proov.domain.group.repository.GroupRepository
import proov.domain.user.event.UserWithdrawn
import proov.domain.user.repository.UserRepository
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock

@Service
class GroupMembershipService(
    private val groupRepository: GroupRepository,

    private val memberRepository: GroupMemberRepository,

    private val userRepository: UserRepository,

    private val clock: Clock,
) {
    @Transactional
    fun join(
        userId: String,
        inviteCode: String,
    ): GroupJoinedResponse {
        userRepository.findByIdForUpdate(userId) ?: throw CustomException(ErrorCode.UNAUTHORIZED)

        // 같은 모임의 가입과 탈퇴 정리를 직렬화해 마지막 자리에 여러 회원이 들어가지 못하게 한다.
        val group = groupRepository.findByInviteCodeForUpdate(inviteCode) ?: throw CustomException(ErrorCode.GROUP_NOT_FOUND)
        if (group.endedAt != null) {
            throw CustomException(ErrorCode.GROUP_CLOSED)
        }

        // 이미 참여한 요청은 새 참여를 만들지 않고 기존 결과를 반환한다. 정원이 찼어도 재시도할 수 있다.
        val existingMember = memberRepository.findByGroupIdAndUserId(
            group.id,
            userId,
        )
        if (existingMember != null) {
            return GroupJoinedResponse.from(existingMember)
        }

        if (memberRepository.countByGroupId(group.id) >= group.capacity) {
            throw CustomException(ErrorCode.GROUP_FULL)
        }

        val joinedMember = memberRepository.saveAndFlush(
            GroupMember.create(
                group.id,
                userId,
            ),
        )

        return GroupJoinedResponse.from(joinedMember)
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    fun removeMembershipsOnWithdrawal(event: UserWithdrawn) {
        // 계정 탈퇴의 회원 잠금 이후에 호출한다. 여러 모임은 같은 IDX 순서로 잠가 교착을 피한다.
        val memberships = memberRepository.findByUserIdOrderByGroupId(event.userId)
        for (member in memberships) {
            val group = groupRepository.findByIdForUpdate(member.groupId)
            if (member.role == GroupMemberRole.OWNER && group != null) {
                group.markAsEnded(clock.instant())
            }

            memberRepository.delete(member)
        }
    }
}
