package proov.domain.promise.repository

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import proov.domain.promise.entity.Promise

interface PromiseRepository : JpaRepository<Promise, String>, PromiseRepositoryCustom, PromiseDetailRepository {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Promise p where p.id = :promiseId")
    fun findByIdForUpdate(
        promiseId: String,
    ): Promise?
}
