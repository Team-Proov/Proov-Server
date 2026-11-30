package proov.domain.auth.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import proov.domain.auth.dto.AppleCredential
import proov.global.common.entity.BaseCreatedEntity

@Entity
@Table(name = "social_credentials")
class SocialCredential protected constructor(
    @Id
    @Column(length = 13, columnDefinition = "varchar(13)", comment = "회원 ID")
    val userId: String,
    @Column(nullable = false, comment = "Apple 클라이언트 ID")
    val clientId: String,
    @Column(nullable = false, length = 8192, comment = "암호화한 Apple 재발급 토큰")
    val encryptedRefreshToken: String,
) : BaseCreatedEntity() {
    fun toAppleCredential(): AppleCredential {
        return AppleCredential(clientId, encryptedRefreshToken)
    }

    companion object {
        fun create(
            userId: String,
            credential: AppleCredential,
        ): SocialCredential {
            return SocialCredential(userId, credential.clientId, credential.encryptedRefreshToken)
        }
    }
}
