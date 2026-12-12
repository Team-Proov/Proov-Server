package proov.domain.auth.component

import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import proov.domain.auth.service.LoginChallengeService

@Component
class LoginChallengeCleanup(
    private val service: LoginChallengeService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(
        fixedDelayString = "\${proov.auth.login-challenge.cleanup-delay:1m}",
        initialDelayString = "\${proov.auth.login-challenge.cleanup-delay:1m}",
    )
    fun deleteExpiredChallenges() {
        val deletedCount = service.deleteExpired()
        if (deletedCount > 0) {
            log.atInfo().addKeyValue("event.action", "auth.challenge.cleaned")
                .addKeyValue("deleted_count", deletedCount).log("만료된 로그인 시도 정리")
        }
    }
}
