package proov.domain.auth.repository

import jakarta.persistence.LockModeType
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import proov.domain.auth.entity.SocialUnlinkTask
import proov.domain.auth.enums.UnlinkTaskStatus
import proov.domain.user.enums.SocialProvider
import java.time.Instant

interface SocialUnlinkTaskRepository : JpaRepository<SocialUnlinkTask, String> {
    fun existsByProviderAndSocialId(
        provider: SocialProvider,
        socialId: String,
    ): Boolean

    fun existsByProviderAndSocialIdAndStatus(
        provider: SocialProvider,
        socialId: String,
        status: UnlinkTaskStatus,
    ): Boolean

    @Query("select distinct task.status from SocialUnlinkTask task where task.id in :taskIds")
    fun findRemainingStatuses(
        taskIds: List<String>,
    ): List<UnlinkTaskStatus>

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select task from SocialUnlinkTask task where task.id = :taskId")
    fun findForUpdate(
        taskId: String,
    ): SocialUnlinkTask?

    @Query("select task.id from SocialUnlinkTask task where task.status = proov.domain.auth.enums.UnlinkTaskStatus.PENDING and task.nextAttemptAt <= :now and (task.leasedUntil is null or task.leasedUntil <= :now) order by task.createdAt")
    fun findReadyIds(
        now: Instant,
        pageable: Pageable,
    ): List<String>
}
