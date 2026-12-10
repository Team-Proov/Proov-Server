package proov.domain.group.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.component.InviteCodeGenerator
import proov.domain.group.entity.Group
import proov.domain.group.repository.IssuedGroupInviteCodeRepository
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

// 발급 이력의 기본 키로 중복을 막고, 모임과 발급 이력을 같은 트랜잭션에서 저장한다.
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
