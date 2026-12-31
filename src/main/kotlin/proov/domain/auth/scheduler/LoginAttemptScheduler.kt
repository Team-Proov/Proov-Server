package proov.domain.auth.scheduler

import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import proov.domain.auth.service.LoginAttemptService

// 로그인 시작 후 만료된 일회용 시도를 설정한 주기마다 한 배치씩 정리한다.
@Component
class LoginAttemptScheduler(
    private val loginAttemptService: LoginAttemptService,
) {
    // 만료된 로그인 시도를 주기적으로 지우는 백그라운드 작업이다. 로그인 시작 API는 로그인 없이 호출할 때마다 행을 저장하므로
    // 정리하지 않으면 테이블이 계속 커진다. 주기와 한 번에 지우는 행 수는 설정값을 따른다.
    @Scheduled(
        fixedDelayString = "\${proov.auth.login-attempt.cleanup-delay}",
        initialDelayString = "\${proov.auth.login-attempt.cleanup-delay}",
    )
    fun deleteExpiredAttempts() {
        loginAttemptService.deleteExpiredAttempts()
    }
}
