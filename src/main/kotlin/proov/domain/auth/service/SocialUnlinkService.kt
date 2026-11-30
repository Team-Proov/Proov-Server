package proov.domain.auth.service

import io.hypersistence.tsid.TSID
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.auth.dto.AppleCredential
import proov.domain.auth.dto.UnlinkClaim
import proov.domain.auth.repository.SocialUnlinkTaskRepository
import java.time.Clock

@Service
class SocialUnlinkService(
    private val repository: SocialUnlinkTaskRepository,
    private val clock: Clock,
) {
    @Transactional(readOnly = true)
    fun readyTaskIds(): List<String> {
        return repository.findReadyIds(clock.instant(), PageRequest.of(0, 20))
    }

    @Transactional
    fun claim(
        taskId: String,
    ): UnlinkClaim? {
        val task = repository.findForUpdate(taskId) ?: return null
        val now = clock.instant()
        if (!task.canClaim(now)) return null
        val leaseToken = TSID.Factory.getTsid().toString()
        task.claim(leaseToken, now)
        val credential = task.clientId?.let { clientId ->
            task.encryptedRefreshToken?.let { AppleCredential(clientId, it) }
        }
        return UnlinkClaim(taskId, leaseToken, task.provider, task.socialId, credential)
    }

    @Transactional
    fun complete(
        claim: UnlinkClaim,
    ) {
        val task = repository.findForUpdate(claim.taskId) ?: return
        // 만료된 작업자가 새 작업자의 상태를 덮어쓰지 않도록 임대 토큰까지 대조한다.
        if (task.leaseToken == claim.leaseToken) repository.delete(task)
    }

    @Transactional
    fun retryLater(
        claim: UnlinkClaim,
    ) {
        val task = repository.findForUpdate(claim.taskId) ?: return
        if (task.leaseToken == claim.leaseToken) task.retryLater(clock.instant())
    }
}
