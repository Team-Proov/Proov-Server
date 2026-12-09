package proov.domain.auth.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import proov.domain.user.enums.SocialProvider
import proov.global.common.entity.BaseCreatedEntity
import java.time.Instant

// 서버가 발급한 로그인 시도를 한 번만 사용하도록 만료와 소비 여부를 DB에 보관한다. 원문은 저장하지 않는다.
@Entity
@Table(
    name = LoginChallenge.TABLE_NAME,
    indexes = [Index(columnList = "expires_at")],
)
class LoginChallenge protected constructor(
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10, updatable = false, comment = "소셜 로그인 제공자")
    val provider: SocialProvider,

    @Column(nullable = false, unique = true, length = 64, updatable = false, comment = "로그인 시도 토큰 해시")
    val loginTokenHash: String,

    @Column(nullable = false, length = 64, updatable = false, comment = "OIDC nonce 해시")
    val nonceHash: String,

    @Column(nullable = false, updatable = false, comment = "로그인 시도 만료 일시")
    val expiresAt: Instant,
) : BaseCreatedEntity() {
    @Id
    @Tsid
    @Column(length = 13, columnDefinition = "varchar(13)", comment = "로그인 시도 IDX")
    lateinit var id: String
        protected set

    @Column(comment = "로그인 시도 사용 일시")
    var usedAt: Instant? = null
        protected set

    companion object {
        const val TABLE_NAME = "login_challenges"

        fun create(
            provider: SocialProvider,
            loginTokenHash: String,
            nonceHash: String,
            expiresAt: Instant,
        ): LoginChallenge {
            require(loginTokenHash.length == 64 && nonceHash.length == 64) { "SHA-256 해시가 필요합니다." }

            return LoginChallenge(provider, loginTokenHash, nonceHash, expiresAt)
        }
    }
}
