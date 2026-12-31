package proov.domain.auth.repository

import org.springframework.data.jpa.repository.JpaRepository
import proov.domain.auth.entity.SocialCredential

interface SocialCredentialRepository : JpaRepository<SocialCredential, String> {
    fun findByUserId(
        userId: String,
    ): List<SocialCredential>

    fun findByUserIdAndClientId(
        userId: String,
        clientId: String,
    ): SocialCredential?
}
