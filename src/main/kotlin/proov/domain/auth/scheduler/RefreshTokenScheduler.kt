package proov.domain.auth.scheduler

import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import proov.domain.auth.repository.RefreshTokenRepository
import java.time.Clock

@Component
class RefreshTokenScheduler(
    private val refreshTokenRepository: RefreshTokenRepository,
    private val clock: Clock,
) {
    // 만료된 Refresh Token 이력을 주기적으로 정리하는 백그라운드 작업이다.
    // 만료 전 이력은 재사용 감지를 위해 남기고, 한 번에 최대 1,000행만 삭제한다.
    @Scheduled(
        fixedDelayString = "\${proov.auth.refresh-cleanup-delay}",
        initialDelayString = "\${proov.auth.refresh-cleanup-delay}",
    )
    @Transactional
    fun deleteExpiredTokens() {
        refreshTokenRepository.deleteExpiredBatch(
            clock.instant(),
            BATCH_SIZE,
        )
    }

    companion object {
        private const val BATCH_SIZE = 1_000
    }
}
