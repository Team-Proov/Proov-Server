package proov.domain.group.event

import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.enums.GroupMemberRole
import proov.domain.group.repository.GroupMemberRepository
import proov.domain.group.repository.GroupRepository
import proov.domain.user.event.UserWithdrawn
import java.time.Clock

// 계정 탈퇴가 롤백되면 모임 종료와 참여 해제도 취소되어야 하므로 탈퇴 트랜잭션 안에서 동기 처리한다.
@Component
class UserWithdrawalListener(
    private val groupRepository: GroupRepository,
    private val memberRepository: GroupMemberRepository,
    private val clock: Clock,
) {
    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    fun removeGroupMemberships(
        event: UserWithdrawn,
    ) {
        // 탈퇴 처리가 먼저 회원 행을 잠근다. 두 회원이 여러 모임을 공유해도 모임 ID 순으로 잠근다.
        val memberships = memberRepository.findByUserIdOrderByGroupId(event.userId)
        for (member in memberships) {
            val group = groupRepository.findLockedById(member.groupId)
            if (member.role == GroupMemberRole.OWNER && group != null) {
                group.markAsEnded(clock.instant())
            }

            memberRepository.delete(member)
        }
    }
}
