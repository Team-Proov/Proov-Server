package proov.common

import jakarta.persistence.EntityManager
import org.hibernate.SessionFactory

// 블록을 실행하는 동안 DB에 보낸 SQL 수를 센다. 조회 대상이 늘어도 쿼리 수가 그대로인지 확인할 때 쓴다.
fun EntityManager.countStatements(
    block: () -> Unit,
): Long {
    val statistics = entityManagerFactory.unwrap(SessionFactory::class.java).statistics
    statistics.isStatisticsEnabled = true
    try {
        statistics.clear()
        block()

        return statistics.prepareStatementCount
    } finally {
        statistics.isStatisticsEnabled = false
    }
}
