package proov.domain.auth.facade

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import proov.domain.auth.component.SocialUnlinkProcessor
import proov.domain.auth.dto.command.WithdrawalCommand
import proov.domain.auth.dto.response.WithdrawalResponse
import proov.domain.auth.enums.RevocationStatus
import proov.domain.auth.service.WithdrawalService

// DB의 탈퇴 처리를 커밋한 다음 외부 연결 해제를 시도해 외부 장애가 탈퇴를 롤백하지 않게 한다.
@Component
class WithdrawalFacade(
    private val withdrawalService: WithdrawalService,
    private val unlinkProcessor: SocialUnlinkProcessor,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun withdraw(
        userId: String,
        command: WithdrawalCommand,
    ): WithdrawalResponse {
        // 삭제와 작업 저장을 먼저 커밋한다. 외부 장애 때문에 계정 삭제가 되돌아가지 않게 한다.
        val result = withdrawalService.withdraw(userId, command.reason, command.detail)
        val taskIds = result.unlinkTaskIds
        val status = when {
            result.manualRevocationRequired -> RevocationStatus.MANUAL_REQUIRED
            taskIds.isEmpty() -> RevocationStatus.NOT_REQUIRED
            else -> unlinkProcessor.processAfterWithdrawal(taskIds)
        }
        log.atInfo().addKeyValue("event.action", "auth.withdrawal").addKeyValue("revocation_status", status.name)
            .addKeyValue("event.outcome", "success").log("회원탈퇴 완료")

        return WithdrawalResponse.from(
            status,
            if (result.manualRevocationRequired) {
                "https://support.apple.com/102571"
            } else {
                null
            },
        )
    }
}
