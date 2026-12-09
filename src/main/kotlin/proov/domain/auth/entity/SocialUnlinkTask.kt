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
import java.time.temporal.ChronoUnit

// 회원 삭제와 함께 커밋해 외부 장애나 서버 재시작으로 연결 해제가 유실되지 않게 한다.
@Entity
@Table(
    name = "social_unlink_tasks",
    uniqueConstraints = [
        UniqueConstraint(name = "uk_unlink_social_account", columnNames = ["provider", "social_id", "client_id"]),
    ],
    indexes = [
        Index(name = "idx_unlink_retry", columnList = "next_attempt_at"),
    ],
)
class SocialUnlinkTask protected constructor(
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10, comment = "소셜 로그인 제공자")
    val provider: SocialProvider,

    @Column(nullable = false, comment = "소셜 계정 IDX")
    val socialId: String,

    @Column(nullable = false, comment = "Apple 클라이언트 ID. 자격증명이 없으면 빈 값")
    val clientId: String,

    @Column(length = 8192, comment = "암호화한 Apple 재발급 토큰")
    val encryptedRefreshToken: String?,
    nextAttemptAt: Instant,
) : BaseCreatedEntity() {
    @Id
    @Tsid
    @Column(length = 13, columnDefinition = "varchar(13)", comment = "연결 해제 작업 IDX")
    lateinit var id: String
        protected set

    @Column(nullable = false, comment = "다음 시도 일시")
    var nextAttemptAt: Instant = nextAttemptAt.truncatedTo(ChronoUnit.MICROS)
        protected set

    @Column(nullable = false, comment = "실패 횟수")
    var attempts: Int = 0
        protected set

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, options = "DEFAULT 'PENDING'", comment = "연결 해제 상태")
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
        private val LEASE_DURATION = Duration.ofSeconds(30)
        private const val BASE_BACKOFF_SECONDS = 30L
        private const val MAX_BACKOFF_SECONDS = 3600L

        fun create(
            provider: SocialProvider,
            socialId: String,
            credential: AppleCredential?,
            now: Instant,
        ): SocialUnlinkTask {
            return SocialUnlinkTask(
                provider,
                socialId,
                credential?.clientId.orEmpty(),
                credential?.encryptedRefreshToken,
                now,
            )
        }
    }

    fun canClaim(
        now: Instant,
    ): Boolean {
        return status == UnlinkTaskStatus.PENDING && !now.isBefore(nextAttemptAt) && leasedUntil?.let { now.isBefore(it) } != true
    }

    fun claim(
        token: String,
        now: Instant,
    ) {
        leaseToken = token
        // 외부 요청 제한(연결 1초 + 읽기 3초)보다 길게 임대하고, 죽은 프로세스의 작업은 회수한다.
        leasedUntil = now.truncatedTo(ChronoUnit.MICROS).plus(LEASE_DURATION)
    }

    fun retryLater(
        now: Instant,
        failureType: String,
    ) {
        attempts += 1
        lastFailureType = failureType.take(255)
        leaseToken = null
        leasedUntil = null
        if (attempts >= MAX_ATTEMPTS) {
            // 수동 확인 전에는 재가입을 막고 오래된 작업이 새 연결을 끊지 못하도록 자동 실행을 중단한다.
            status = UnlinkTaskStatus.MANUAL_REQUIRED
        } else {
            val delaySeconds = minOf(
                MAX_BACKOFF_SECONDS,
                BASE_BACKOFF_SECONDS * (1L shl attempts),
            )
            nextAttemptAt = now.truncatedTo(ChronoUnit.MICROS).plusSeconds(delaySeconds)
        }
    }
}
