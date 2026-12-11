package proov.domain.auth.entity

import io.hypersistence.utils.hibernate.id.Tsid
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import proov.domain.auth.dto.AppleCredential
import proov.global.common.entity.BaseCreatedEntity

@Entity
@Table(
    name = "social_credentials",
    uniqueConstraints = [
        UniqueConstraint(name = "uk_social_credential_client", columnNames = ["user_id", "client_id"]),
    ],
)
class SocialCredential protected constructor(
    @Column(nullable = false, length = 13, columnDefinition = "varchar(13)", comment = "회원 IDX")
    val userId: String,

    @Column(nullable = false, comment = "Apple 클라이언트 IDX")
    val clientId: String,
    encryptedRefreshToken: String,
) : BaseCreatedEntity() {
    @Id
    @Tsid
    @Column(length = 13, columnDefinition = "varchar(13)", comment = "소셜 자격증명 IDX")
    lateinit var id: String
        protected set

    @Column(nullable = false, length = 8192, comment = "암호화한 Apple 재발급 토큰")
    var encryptedRefreshToken: String = encryptedRefreshToken
        protected set

    companion object {
        fun create(
            userId: String,
            credential: AppleCredential,
        ): SocialCredential {
            return SocialCredential(userId, credential.clientId, credential.encryptedRefreshToken)
        }
    }

    fun replaceToken(
        credential: AppleCredential,
    ) {
        require(credential.clientId == clientId)
        encryptedRefreshToken = credential.encryptedRefreshToken
    }

    fun toAppleCredential(): AppleCredential {
        return AppleCredential(clientId, encryptedRefreshToken)
    }
}
