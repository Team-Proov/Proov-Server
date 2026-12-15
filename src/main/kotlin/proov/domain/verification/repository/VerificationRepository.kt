package proov.domain.verification.repository

import org.springframework.data.jpa.repository.JpaRepository
import proov.domain.verification.entity.Verification
import java.time.LocalDate

interface VerificationRepository : JpaRepository<Verification, String>, VerificationRecordRepository {
    fun countByPromiseId(
        promiseId: String,
    ): Long

    fun countByPromiseIdAndVerifiedOn(
        promiseId: String,
        verifiedOn: LocalDate,
    ): Long
}
