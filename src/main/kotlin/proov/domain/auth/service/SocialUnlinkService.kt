package proov.domain.auth.service

import io.hypersistence.tsid.TSID
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.auth.dto.AppleCredential
import proov.domain.auth.dto.UnlinkClaim
import proov.domain.auth.enums.RevocationStatus
import proov.domain.auth.enums.UnlinkTaskStatus
import proov.domain.auth.repository.SocialUnlinkTaskRepository
import java.time.Clock
import java.time.temporal.ChronoUnit

@Service
class SocialUnlinkService(
    private val socialUnlinkTaskRepository: SocialUnlinkTaskRepository,
    private val clock: Clock,
) {
    @Transactional(readOnly = true)
    fun readyTaskIds(): List<String> {
        return socialUnlinkTaskRepository.findReadyIds(
            clock.instant().truncatedTo(ChronoUnit.MICROS),
            PageRequest.of(0, BATCH_SIZE),
        )
    }

    @Transactional(readOnly = true)
    fun revocationStatus(
        taskIds: List<String>,
    ): RevocationStatus {
        val remaining = socialUnlinkTaskRepository.findRemainingStatuses(taskIds)

        return when {
            UnlinkTaskStatus.MANUAL_REQUIRED in remaining -> RevocationStatus.MANUAL_REQUIRED
            UnlinkTaskStatus.PENDING in remaining -> RevocationStatus.PENDING
            else -> RevocationStatus.COMPLETED
        }
    }

    @Transactional
    fun claim(
        taskId: String,
    ): UnlinkClaim? {
        val task = socialUnlinkTaskRepository.findForUpdate(taskId) ?: return null
        val now = clock.instant()
        if (!task.canClaim(now)) {
            return null
        }
        val leaseToken = TSID.Factory.getTsid().toString()
        task.claim(leaseToken, now)
        val credential = task.encryptedRefreshToken?.let {
            AppleCredential(task.clientId, it)
        }

        return UnlinkClaim(taskId, leaseToken, task.provider, task.socialId, credential)
    }

    @Transactional
    fun complete(
        claim: UnlinkClaim,
    ) {
        val task = socialUnlinkTaskRepository.findForUpdate(claim.taskId) ?: return
        // 만료된 작업자가 새 작업자의 상태를 덮어쓰지 않도록 임대 토큰까지 대조한다.
        if (task.leaseToken == claim.leaseToken) {
            socialUnlinkTaskRepository.delete(task)
        }
    }

    @Transactional
    fun retryLater(
        claim: UnlinkClaim,
        failureType: String,
    ) {
        val task = socialUnlinkTaskRepository.findForUpdate(claim.taskId) ?: return
        if (task.leaseToken == claim.leaseToken) {
            task.retryLater(
                clock.instant(),
                failureType,
            )
        }
    }

    companion object {
        private const val BATCH_SIZE = 20
    }
}
