package proov.domain.auth.repository

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import proov.domain.auth.entity.LoginAttempt
import proov.domain.user.enums.SocialProvider
import java.time.Instant

interface LoginAttemptRepository : JpaRepository<LoginAttempt, String> {
    // 시작할 때 고른 제공자까지 일치해야 같은 로그인 시도로 인정한다.
    fun findByLoginTokenHashAndProvider(
        loginTokenHash: String,
        provider: SocialProvider,
    ): LoginAttempt?

    // 사용 여부와 만료를 UPDATE 조건에 넣어, 동시에 제출된 요청 중 하나만 1행을 바꾸게 한다.
    // 일괄 갱신은 감사 리스너를 거치지 않으므로 수정 시각도 함께 기록한다.
    // 호출부는 이 트랜잭션에서 LoginAttempt 엔티티를 먼저 읽지 않으므로 영속성 컨텍스트를 비울 필요가 없다.
    @Modifying
    @Query(
        """
            update LoginAttempt attempt
            set attempt.usedAt = :usedAt,
                attempt.updatedAt = :usedAt
            where attempt.id = :loginAttemptId
              and attempt.usedAt is null
              and attempt.expiresAt > :usedAt
        """,
    )
    fun markAsUsedIfAvailable(
        loginAttemptId: String,
        usedAt: Instant,
    ): Int
}
