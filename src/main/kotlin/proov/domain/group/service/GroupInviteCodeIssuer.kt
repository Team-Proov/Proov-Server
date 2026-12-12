package proov.domain.group.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.component.InviteCodeGenerator
import proov.domain.group.entity.Group
import proov.domain.group.repository.IssuedGroupInviteCodeRepository
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

// 후보 코드를 발급 이력에 예약한다. 모임 저장이 롤백되면 예약도 취소되도록 호출자의 트랜잭션에 참여한다.
@Service
@Transactional(propagation = Propagation.MANDATORY)
class GroupInviteCodeIssuer(
    private val generator: InviteCodeGenerator,
    private val repository: IssuedGroupInviteCodeRepository,
) {
    // 내보내기에서 잠근 모임의 이전 코드는 이력에 계속 남고 새 코드만 현재 초대로 사용된다.
    fun replaceInviteCode(
        group: Group,
    ) {
        repository.retainIssuedCode(group.inviteCode)
        val replacement = issueUnusedCode() ?: throw CustomException(ErrorCode.SERVICE_UNAVAILABLE)
        group.replaceInviteCode(replacement)
    }

    fun issueUnusedCode(): String? {
        repeat(MAX_ATTEMPTS) {
            val candidate = generator.generate()
            if (repository.reserveUnusedCode(candidate) == 1) {
                return candidate
            }
        }

        return null
    }

    companion object {
        private const val MAX_ATTEMPTS = 3
    }
}
