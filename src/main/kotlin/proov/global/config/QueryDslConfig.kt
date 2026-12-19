package proov.global.config

import com.querydsl.jpa.HQLTemplates
import com.querydsl.jpa.impl.JPAQueryFactory
import jakarta.persistence.EntityManager
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration
class QueryDslConfig {
    @Bean
    fun jpaQueryFactory(
        entityManager: EntityManager,
    ): JPAQueryFactory {
        // Hibernate의 하위 쿼리 LIMIT을 직렬화해 공약별 인증 조회 건수를 DB에서 제한한다.
        return JPAQueryFactory(HQLTemplates.DEFAULT, entityManager)
    }
}
