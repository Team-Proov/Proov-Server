package proov.domain.auth.repository

import org.springframework.data.jpa.repository.JpaRepository
import proov.domain.auth.entity.SocialCredential

interface SocialCredentialRepository : JpaRepository<SocialCredential, String>
