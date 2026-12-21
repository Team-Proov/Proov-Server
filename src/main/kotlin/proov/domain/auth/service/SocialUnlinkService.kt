package proov.domain.auth.service

import io.hypersistence.tsid.TSID
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.auth.dto.AppleCredential
import proov.domain.auth.dto.UnlinkClaim
import proov.domain.auth.entity.SocialUnlinkTask
import proov.domain.auth.enums.RevocationStatus
import proov.domain.auth.enums.UnlinkTaskStatus
import proov.domain.auth.repository.SocialUnlinkTaskRepository
import proov.domain.user.enums.SocialProvider
import proov.global.config.SocialUnlinkProperties
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit

// 소셜 연결 해제 작업의 임대와 결과 기록을 짧은 트랜잭션으로 처리한다. 외부 제공자 호출은 SocialUnlinkProcessor가
// 이 서비스의 트랜잭션 사이에서 실행한다. 외부 호출에 걸린 시간이 임대 판정에 반영되도록 각 메서드가 실행 시점의 시각을 읽는다.
@Service
class SocialUnlinkService(
    private val socialUnlinkTaskRepository: SocialUnlinkTaskRepository,
    private val properties: SocialUnlinkProperties,
    private val clock: Clock,
) {
    // 작업을 잠가 다른 작업자가 가져가지 않았는지 확인하고 임대를 기록한다. 가져갈 수 없으면 null을 반환한다.
    @Transactional
    fun claim(
        taskId: String,
    ): UnlinkClaim? {
        // 이미 해제에 성공해 삭제된 작업이다.
        val task = socialUnlinkTaskRepository.findByIdForUpdate(taskId) ?: return null
        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)

        // 수동 확인 대상이거나 아직 시도 시각 전이거나 다른 작업자가 임대 중인 작업은 건너뛴다.
        if (!task.canClaim(now)) {
            return null
        }

        val leaseToken = TSID.Factory.getTsid().toString()
        task.claim(leaseToken, now)

        return UnlinkClaim.from(task, leaseToken)
    }

    // 외부 해제가 끝난 작업을 삭제한다. 삭제되면 같은 소셜 계정으로 다시 가입할 수 있다.
    @Transactional
    fun complete(
        claim: UnlinkClaim,
    ) {
        val task = socialUnlinkTaskRepository.findByIdForUpdate(claim.taskId) ?: return

        // 임대가 만료된 뒤 다른 작업자가 가져간 작업이면 그 작업자의 결과에 맡기고 건드리지 않는다.
        if (task.leaseToken == claim.leaseToken) {
            socialUnlinkTaskRepository.delete(task)
        }
    }

    // 외부 해제가 실패한 작업의 다음 시도 시각을 늦춘다. 실패가 누적되면 엔티티가 수동 확인 상태로 바꾼다.
    @Transactional
    fun retryLater(
        claim: UnlinkClaim,
        failureType: String,
    ) {
        val task = socialUnlinkTaskRepository.findByIdForUpdate(claim.taskId) ?: return
        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)

        if (task.leaseToken == claim.leaseToken) {
            task.retryLater(now, failureType)
        }
    }

    @Transactional(readOnly = true)
    fun findReadyTaskIds(): List<String> {
        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val firstBatch = PageRequest.of(0, properties.retryBatchSize)

        return socialUnlinkTaskRepository.findReadyIds(UnlinkTaskStatus.PENDING, now, firstBatch)
    }

    // 탈퇴 응답에 담을 연결 해제 상태다. 해제에 성공한 작업은 삭제되므로 남은 작업의 상태로 판단한다.
    @Transactional(readOnly = true)
    fun getRevocationStatus(
        taskIds: List<String>,
    ): RevocationStatus {
        val remainingStatuses = socialUnlinkTaskRepository.findRemainingStatuses(taskIds)

        return when {
            UnlinkTaskStatus.MANUAL_REQUIRED in remainingStatuses -> RevocationStatus.MANUAL_REQUIRED
            UnlinkTaskStatus.PENDING in remainingStatuses -> RevocationStatus.PENDING
            else -> RevocationStatus.COMPLETED
        }
    }

    // 탈퇴한 계정의 연결 해제가 남아 있는 동안 같은 소셜 계정의 로그인과 재가입을 막는다.
    // 해제 전에 다시 가입하면 뒤늦게 실행된 해제가 새 회원의 소셜 연결을 끊기 때문이다.
    @Transactional(readOnly = true)
    fun validateUnlinkCompleted(
        provider: SocialProvider,
        socialId: String,
    ) {
        // 자동 시도를 멈춘 작업은 기다려도 풀리지 않으므로, 앱이 문의를 안내하도록 다른 코드로 알린다.
        val isManualRequired = socialUnlinkTaskRepository.existsByProviderAndSocialIdAndStatus(
            provider,
            socialId,
            UnlinkTaskStatus.MANUAL_REQUIRED,
        )
        if (isManualRequired) {
            throw CustomException(ErrorCode.WITHDRAWAL_MANUAL_REQUIRED)
        }

        if (socialUnlinkTaskRepository.existsByProviderAndSocialId(provider, socialId)) {
            throw CustomException(ErrorCode.WITHDRAWAL_PENDING)
        }
    }

    // 탈퇴하는 회원의 연결 해제 작업을 저장한다. 회원탈퇴의 트랜잭션에 참여해 회원 삭제와 함께 커밋한다.
    // 값이 null인 항목은 서버가 해제할 수 없어 수동 확인이 필요한 작업이다.
    @Transactional
    fun createTasks(
        provider: SocialProvider,
        socialId: String,
        credentials: List<AppleCredential?>,
        createdAt: Instant,
    ): List<SocialUnlinkTask> {
        return socialUnlinkTaskRepository.saveAll(
            credentials.map { SocialUnlinkTask.create(provider, socialId, it, createdAt) },
        )
    }
}
