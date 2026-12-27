package proov.domain.promise.repository

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import proov.domain.promise.entity.Promise

interface PromiseRepository : JpaRepository<Promise, String>, PromiseRepositoryCustom {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Promise p where p.id = :promiseId")
    fun findByIdForUpdate(
        promiseId: String,
    ): Promise?

    // 엔티티 조회에는 삭제되지 않은 행만 걸리므로, 삭제한 공약과 나간 모임의 공약도 보도록 네이티브 쿼리를 쓴다.
    @Query(
        value = """
            select exists(
                select 1
                from promises p
                join group_members gm on gm.id = p.group_member_id
                where gm.user_id = :authorId
            )
        """,
        nativeQuery = true,
    )
    fun existsIncludingDeletedByAuthorId(
        authorId: String,
    ): Boolean
}
