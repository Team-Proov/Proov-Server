package proov.domain.group.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.group.component.InviteCodeGenerator
import proov.domain.group.repository.IssuedInviteCodeRepository
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

// 난수 생성과 중복 방지 이력 저장을 조합해 아직 발급되지 않은 초대 코드를 제공한다.
@Service
class InviteCodeService(
    private val inviteCodeGenerator: InviteCodeGenerator,
    private val issuedInviteCodeRepository: IssuedInviteCodeRepository,
) {
    // 기본 REQUIRED 전파로 모임 생성 트랜잭션에 참여한다. 모임 생성이 실패하면 발급 이력도 함께 롤백된다.
    @Transactional
    fun issueUniqueCode(): String {
        repeat(MAX_CODE_GENERATION_ATTEMPTS) {
            val inviteCodeCandidate = inviteCodeGenerator.generate()

            // DB 기본 키로 동시 중복 발급과 과거 코드 재사용을 막고, 충돌한 경우에만 새 후보로 재시도한다.
            if (issuedInviteCodeRepository.recordIfUnused(inviteCodeCandidate) == 1) {
                return inviteCodeCandidate
            }
        }

        throw CustomException(ErrorCode.INVITE_CODE_GENERATION_FAILED)
    }

    companion object {
        private const val MAX_CODE_GENERATION_ATTEMPTS = 3
    }
}
