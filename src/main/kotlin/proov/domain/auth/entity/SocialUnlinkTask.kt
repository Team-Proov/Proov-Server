package proov.domain.auth.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import proov.domain.auth.dto.AppleCredential
import proov.domain.auth.enums.UnlinkTaskStatus
import proov.domain.user.enums.SocialProvider
import proov.global.common.entity.BaseCreatedEntity
import java.time.Duration
import java.time.Instant

// 탈퇴한 회원의 소셜 연결을 해제하는 작업이다. 회원 삭제와 같은 트랜잭션에서 저장해, 외부 제공자 장애나 서버 재시작이 있어도
// 해제가 누락되지 않게 한다. 해제에 성공하면 행을 물리 삭제하고, 남아 있는 동안에는 같은 소셜 계정의 로그인과 재가입을 막는다.
@Entity
@Table(
    name = "social_unlink_tasks",
    comment = "소셜 연결 해제 작업",
    uniqueConstraints = [
        UniqueConstraint(name = "uk_social_unlink_tasks_social_account", columnNames = ["provider", "social_id", "client_id"]),
    ],
    indexes = [
        Index(name = "idx_social_unlink_tasks_next_attempt_at", columnList = "next_attempt_at"),
    ],
)
class SocialUnlinkTask protected constructor(
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10, updatable = false, comment = "소셜 로그인 제공자")
    val provider: SocialProvider,

    // 회원 행의 소셜 계정 ID는 탈퇴와 함께 지우므로, 해제 요청에 쓸 값을 여기에 옮겨 둔다.
    @Column(nullable = false, updatable = false, comment = "소셜 계정 ID")
    val socialId: String,

    @Column(nullable = false, updatable = false, comment = "Apple Client ID. 재발급 토큰이 없는 작업은 빈 값")
    val clientId: String,

    @Column(length = 8192, updatable = false, comment = "암호화한 Apple 재발급 토큰")
    val encryptedRefreshToken: String?,
    nextAttemptAt: Instant,
) : BaseCreatedEntity() {
    @Id
    @Tsid
    @Column(length = 13, comment = "소셜 연결 해제 작업 IDX")
    lateinit var id: String
        protected set

    @Column(nullable = false, comment = "다음 시도 가능 일시")
    var nextAttemptAt: Instant = nextAttemptAt
        protected set

    @Column(nullable = false, comment = "실패 횟수")
    var attempts: Int = 0
        protected set

    // Apple은 저장한 재발급 토큰이 있어야 폐기를 요청할 수 있다. 토큰 없이 탈퇴한 계정은 처음부터 수동 확인 대상이다.
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, comment = "연결 해제 상태")
    var status: UnlinkTaskStatus = if (provider == SocialProvider.APPLE && encryptedRefreshToken == null) {
        UnlinkTaskStatus.MANUAL_REQUIRED
    } else {
        UnlinkTaskStatus.PENDING
    }
        protected set

    @Column(length = 255, comment = "마지막 실패 예외 타입")
    var lastFailureType: String? = null
        protected set

    @Column(length = 13, comment = "작업 임대 IDX")
    var leaseToken: String? = null
        protected set

    @Column(comment = "작업 임대 만료 일시")
    var leasedUntil: Instant? = null
        protected set

    companion object {
        const val MAX_ATTEMPTS = 5

        // 외부 요청의 대기 한도(연결 1초, 읽기 3초)보다 길게 임대한다. 그 안에 결과를 기록하지 못한 작업은 다른 작업자가 가져간다.
        private val LEASE_DURATION = Duration.ofSeconds(30)
        private const val BASE_BACKOFF_SECONDS = 30L
        private const val MAX_BACKOFF_SECONDS = 3_600L

        fun create(
            provider: SocialProvider,
            socialId: String,
            appleCredential: AppleCredential?,
            requestedAt: Instant,
        ): SocialUnlinkTask {
            val clientId = appleCredential?.clientId.orEmpty()
            val encryptedRefreshToken = appleCredential?.encryptedRefreshToken

            return SocialUnlinkTask(provider, socialId, clientId, encryptedRefreshToken, requestedAt)
        }
    }

    // 자동 시도 대상이고 시도 시각이 됐으며, 다른 작업자의 임대가 없거나 이미 만료된 작업만 가져갈 수 있다.
    fun canClaim(
        now: Instant,
    ): Boolean {
        val isLeased = leasedUntil?.let { now.isBefore(it) } == true

        return status == UnlinkTaskStatus.PENDING && !now.isBefore(nextAttemptAt) && !isLeased
    }

    fun claim(
        leaseToken: String,
        now: Instant,
    ) {
        this.leaseToken = leaseToken
        leasedUntil = now.plus(LEASE_DURATION)
    }

    // 실패할 때마다 대기 시간을 두 배로 늘려(1분, 2분, 4분, 8분) 장애가 난 제공자를 연달아 호출하지 않는다.
    fun retryLater(
        now: Instant,
        failureType: String,
    ) {
        attempts += 1
        lastFailureType = failureType.take(255)
        leaseToken = null
        leasedUntil = null

        // 다섯 번 실패하면 자동 시도를 멈추고 수동 확인으로 넘긴다. 확인 전에는 같은 계정의 재가입을 계속 막는다.
        if (attempts >= MAX_ATTEMPTS) {
            status = UnlinkTaskStatus.MANUAL_REQUIRED

            return
        }

        val doubledBackoffSeconds = BASE_BACKOFF_SECONDS shl attempts
        val backoffSeconds = minOf(MAX_BACKOFF_SECONDS, doubledBackoffSeconds)
        nextAttemptAt = now.plusSeconds(backoffSeconds)
    }
}
