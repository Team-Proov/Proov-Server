package proov.domain.auth.scheduler

import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import proov.domain.auth.component.SocialUnlinkProcessor
import proov.domain.auth.service.SocialUnlinkService

@Component
class SocialUnlinkScheduler(
    private val socialUnlinkService: SocialUnlinkService,
    private val socialUnlinkProcessor: SocialUnlinkProcessor,
) {
    // 탈퇴 직후 해제하지 못한 소셜 연결을 주기적으로 다시 시도하는 백그라운드 작업이다.
    // 시도 시각이 된 작업을 설정한 수만큼 읽어 하나씩 처리한다. 외부 호출이 있어 이 메서드에는 트랜잭션을 걸지 않는다.
    @Scheduled(
        fixedDelayString = "\${proov.auth.social-unlink.retry-delay}",
        initialDelayString = "\${proov.auth.social-unlink.retry-delay}",
    )
    fun retryPendingUnlinks() {
        socialUnlinkService.findReadyTaskIds().forEach { socialUnlinkProcessor.process(it) }
    }
}
