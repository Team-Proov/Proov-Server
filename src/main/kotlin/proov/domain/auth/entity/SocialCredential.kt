package proov.domain.auth.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import proov.domain.auth.dto.AppleCredential
import proov.global.common.entity.BaseCreatedEntity

// 회원탈퇴 때 Apple에 폐기를 요청할 재발급 토큰이다. 로그인과 가입에서 인가 코드를 교환해 받고 암호문으로만 보관한다.
// 탈퇴하면 연결 해제 작업으로 옮긴 뒤 행을 물리 삭제하므로 소프트 삭제 대상이 아니다.
@Entity
@Table(
    name = "social_credentials",
    comment = "소셜 재발급 토큰",
    uniqueConstraints = [
        UniqueConstraint(name = "uk_social_credentials_user_client", columnNames = ["user_id", "client_id"]),
    ],
)
class SocialCredential protected constructor(
    @Column(nullable = false, length = 13, updatable = false, comment = "회원 IDX")
    val userId: String,

    // 같은 회원이 여러 앱(Client ID)으로 로그인하면 앱마다 재발급 토큰이 따로 발급된다.
    @Column(nullable = false, updatable = false, comment = "Apple Client ID")
    val clientId: String,
    encryptedRefreshToken: String,
) : BaseCreatedEntity() {
    @Id
    @Tsid
    @Column(length = 13, comment = "소셜 재발급 토큰 IDX")
    lateinit var id: String
        protected set

    @Column(nullable = false, length = 8192, comment = "암호화한 Apple 재발급 토큰")
    var encryptedRefreshToken: String = encryptedRefreshToken
        protected set

    companion object {
        fun create(
            userId: String,
            appleCredential: AppleCredential,
        ): SocialCredential {
            return SocialCredential(userId, appleCredential.clientId, appleCredential.encryptedRefreshToken)
        }
    }

    // 다시 로그인하면 새로 교환한 재발급 토큰으로 바꾼다. 폐기 요청에는 가장 최근 토큰을 쓴다.
    fun replaceRefreshToken(
        appleCredential: AppleCredential,
    ) {
        require(appleCredential.clientId == clientId) { "같은 Client ID의 재발급 토큰만 교체할 수 있습니다." }
        encryptedRefreshToken = appleCredential.encryptedRefreshToken
    }

    fun toAppleCredential(): AppleCredential {
        return AppleCredential.of(clientId, encryptedRefreshToken)
    }
}
