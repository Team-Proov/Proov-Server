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
import proov.domain.user.enums.SocialProvider
import proov.global.common.entity.BaseCreatedEntity
import java.time.Duration
import java.time.Instant

/** 회원 삭제와 함께 커밋해 외부 장애나 서버 재시작으로 연결 해제가 유실되지 않게 한다. */
@Entity
@Table(
    name = "social_unlink_tasks",
    uniqueConstraints = [UniqueConstraint(name = "uk_unlink_social_account", columnNames = ["provider", "social_id", "client_id"])],
    indexes = [Index(name = "idx_unlink_retry", columnList = "next_attempt_at")],
)
class SocialUnlinkTask protected constructor(
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10, comment = "소셜 로그인 제공자")
    val provider: SocialProvider,
    @Column(nullable = false, comment = "소셜 계정 ID")
    val socialId: String,
    @Column(nullable = false, comment = "Apple 클라이언트 ID. Kakao는 빈 값")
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
    var nextAttemptAt: Instant = nextAttemptAt
        protected set

    @Column(nullable = false, comment = "실패 횟수")
    var attempts: Int = 0
        protected set

    @Column(length = 13, comment = "작업 임대 ID")
    var leaseToken: String? = null
        protected set

    @Column(comment = "작업 임대 만료 일시")
    var leasedUntil: Instant? = null
        protected set

    fun canClaim(
        now: Instant,
    ): Boolean {
        return !now.isBefore(nextAttemptAt) && leasedUntil?.let { now.isBefore(it) } != true
    }

    fun claim(
        token: String,
        now: Instant,
    ) {
        leaseToken = token
        // 외부 요청 제한(연결 1초 + 읽기 3초)보다 길게 임대하고, 죽은 프로세스의 작업은 회수한다.
        leasedUntil = now.plusSeconds(30)
    }

    fun retryLater(
        now: Instant,
    ) {
        attempts += 1
        leaseToken = null
        leasedUntil = null
        nextAttemptAt = now.plus(Duration.ofSeconds(minOf(3600L, 30L * (1L shl minOf(attempts, 7)))))
    }

    companion object {
        fun create(
            provider: SocialProvider,
            socialId: String,
            credential: AppleCredential?,
            now: Instant,
        ): SocialUnlinkTask {
            return SocialUnlinkTask(provider, socialId, credential?.clientId.orEmpty(), credential?.encryptedRefreshToken, now)
        }
    }
}
