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
    // 소셜 계정 하나에 남은 해제 작업의 상태다. 해제가 끝났거나 탈퇴한 적 없는 계정은 비어 있다.
    @Query(
        """
            select distinct task.status
            from SocialUnlinkTask task
            where task.provider = :provider
              and task.socialId = :socialId
        """,
    )
    fun findRemainingStatusesBySocialAccount(
        provider: SocialProvider,
        socialId: String,
    ): List<UnlinkTaskStatus>

    // 해제에 성공한 작업은 삭제되므로, 결과에 없는 작업은 완료된 것이다.
    @Query("select distinct task.status from SocialUnlinkTask task where task.id in :taskIds")
    fun findRemainingStatuses(
        taskIds: List<String>,
    ): List<UnlinkTaskStatus>

    // 작업 한 행을 잠가 임대 여부 확인과 임대 기록을 한 작업자씩 처리한다. 잠금은 임대를 기록한 짧은 트랜잭션이 끝나면 풀린다.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select task from SocialUnlinkTask task where task.id = :taskId")
    fun findByIdForUpdate(
        taskId: String,
    ): SocialUnlinkTask?

    // 시도 시각이 됐고 임대가 없거나 만료된 작업의 ID만 읽는다. 여기서는 잠그지 않고, 실제 선점은 작업별 임대 트랜잭션이 결정한다.
    @Query(
        """
            select task.id
            from SocialUnlinkTask task
            where task.status = :status
              and task.nextAttemptAt <= :now
              and (task.leasedUntil is null or task.leasedUntil <= :now)
            order by task.nextAttemptAt, task.id
        """,
    )
    fun findReadyIds(
        status: UnlinkTaskStatus,
        now: Instant,
        pageable: Pageable,
    ): List<String>
}
