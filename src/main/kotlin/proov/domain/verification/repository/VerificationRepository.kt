package proov.domain.verification.repository

import org.springframework.data.jpa.repository.JpaRepository
import proov.domain.verification.entity.Verification

interface VerificationRepository : JpaRepository<Verification, String>, VerificationRepositoryCustom {
    fun findByIdAndPromiseId(
        id: String,
        promiseId: String,
    ): Verification?

    fun countByPromiseId(
        promiseId: String,
    ): Long
}
