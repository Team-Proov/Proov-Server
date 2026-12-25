package proov.domain.verification.repository

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import proov.domain.verification.entity.Verification

interface VerificationRepository : JpaRepository<Verification, String>, VerificationRepositoryCustom {
    fun findByIdAndPromiseId(
        id: String,
        promiseId: String,
    ): Verification?

    // 공약에 남은 인증의 ID만 읽는다. 공약을 삭제할 때 인증에 붙인 사진을 찾는 데 쓴다.
    @Query("select verification.id from Verification verification where verification.promiseId = :promiseId")
    fun findIdsByPromiseId(
        promiseId: String,
    ): List<String>
}
