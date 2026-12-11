package proov.domain.group.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.component.InviteCodeGenerator
import proov.domain.group.repository.IssuedGroupInviteCodeRepository

// 후보 코드를 발급 이력에 예약한다. 모임 저장이 롤백되면 예약도 취소되도록 호출자의 트랜잭션에 참여한다.
@Service
@Transactional(propagation = Propagation.MANDATORY)
class GroupInviteCodeIssuer(
    private val generator: InviteCodeGenerator,
    private val repository: IssuedGroupInviteCodeRepository,
) {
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
