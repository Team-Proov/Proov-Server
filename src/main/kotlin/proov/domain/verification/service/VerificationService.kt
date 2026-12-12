package proov.domain.verification.service

import org.springframework.stereotype.Service
import proov.domain.verification.repository.VerificationRepository

@Service
class VerificationService(
    private val verificationRepository: VerificationRepository,
) {
    // 단일 COUNT 조회이므로 서비스 트랜잭션을 별도로 열지 않는다.
    fun countByPromiseId(
        promiseId: String,
    ): Long {
        return verificationRepository.countByPromiseId(promiseId)
    }
}
