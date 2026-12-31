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
import proov.domain.user.enums.SocialProvider
import proov.global.common.entity.BaseCreatedEntity
import java.time.Instant

// 로그인 시작 API가 발급한 일회용 로그인 시도다. 만료 시각과 사용 여부를 DB에 남겨 같은 시도를 한 번만 쓰게 한다.
// 만료된 행은 정리 작업이 물리 삭제하므로 소프트 삭제 대상이 아니다.
@Entity
@Table(
    name = "login_attempts",
    comment = "로그인 시도",
    uniqueConstraints = [
        UniqueConstraint(name = "uk_login_attempts_login_token_hash", columnNames = ["login_token_hash"]),
    ],
    indexes = [
        Index(name = "idx_login_attempts_expires_at_id", columnList = "expires_at, id"),
    ],
)
class LoginAttempt protected constructor(
    // 시작할 때 고른 제공자로만 로그인할 수 있게 해, 다른 제공자의 ID 토큰을 같은 시도에 붙이지 못하게 한다.
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10, updatable = false, comment = "소셜 로그인 제공자")
    val provider: SocialProvider,

    // 저장소가 유출돼도 로그인 요청을 만들 수 없도록 loginToken과 nonce는 원문 대신 해시만 저장한다.
    @Column(nullable = false, length = 64, updatable = false, comment = "로그인 시도 토큰 해시")
    val loginTokenHash: String,

    @Column(nullable = false, length = 64, updatable = false, comment = "OIDC nonce 해시")
    val nonceHash: String,

    @Column(nullable = false, updatable = false, comment = "로그인 시도 만료 일시")
    val expiresAt: Instant,
) : BaseCreatedEntity() {
    // 앱이 보낸 loginToken의 해시로 조회하지만 식별자는 RefreshToken처럼 TSID를 따로 둔다.
    // 사용 처리와 회원가입 트랜잭션에는 이 ID만 넘겨, 비밀값에서 만든 해시가 식별자로 돌아다니지 않게 한다.
    @Id
    @Tsid
    @Column(length = 13, comment = "로그인 시도 IDX")
    lateinit var id: String
        protected set

    @Column(comment = "로그인 시도 사용 일시")
    var usedAt: Instant? = null
        protected set

    companion object {
        fun create(
            provider: SocialProvider,
            loginTokenHash: String,
            nonceHash: String,
            expiresAt: Instant,
        ): LoginAttempt {
            // 원문을 그대로 넘기는 실수를 저장 전에 막는다. SHA-256 해시는 16진수 64자다.
            require(loginTokenHash.length == 64 && nonceHash.length == 64) { "SHA-256 해시가 필요합니다." }

            return LoginAttempt(provider, loginTokenHash, nonceHash, expiresAt)
        }
    }
}
