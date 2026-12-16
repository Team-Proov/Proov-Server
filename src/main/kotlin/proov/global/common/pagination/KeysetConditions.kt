package proov.global.common.pagination

import com.querydsl.core.types.dsl.BooleanExpression
import com.querydsl.core.types.dsl.DateTimeExpression
import com.querydsl.core.types.dsl.StringExpression
import java.time.Instant

object KeysetConditions {
    // 시각이 같으면 ID로 순서를 이어 동일 시각의 항목도 빠짐없이 조회한다. 첫 페이지에는 조건이 없다.
    fun afterDescending(
        timestamp: DateTimeExpression<Instant>,
        id: StringExpression,
        cursor: TimeCursor?,
    ): BooleanExpression? {
        return cursor?.let { timestamp.lt(it.timestamp).or(timestamp.eq(it.timestamp).and(id.lt(it.id))) }
    }
}
