package proov.domain.auth.repository

import jakarta.persistence.EntityManager
import org.springframework.stereotype.Repository
import proov.domain.auth.entity.LoginChallenge
import java.time.Instant

@Repository
class LoginChallengeRepositoryCustomImpl(
    private val entityManager: EntityManager,
) : LoginChallengeRepositoryCustom {
    override fun deleteExpiredBatch(
        now: Instant,
        batchSize: Int,
    ): Int {
        // 여러 인스턴스의 정리 작업이 같은 만료 행을 기다리지 않도록 PostgreSQL SKIP LOCKED를 사용한다.
        return entityManager.createNativeQuery(
            """
                delete from ${LoginChallenge.TABLE_NAME}
                where id in (
                    select id from ${LoginChallenge.TABLE_NAME}
                    where expires_at <= :now
                    order by expires_at, id
                    limit :batchSize
                    for update skip locked
                )
            """,
        )
            .setParameter("now", now)
            .setParameter("batchSize", batchSize)
            .executeUpdate()
    }
}
