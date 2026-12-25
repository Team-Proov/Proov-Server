package proov.common

import io.kotest.core.spec.style.FunSpec
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import proov.TestcontainersConfiguration
import proov.config.TestOAuthCredentials

// 컨트롤러 테스트가 공유하는 Spring·MockMvc·테스트 DB 구성이다.
// 동시 요청과 커밋 후 상태를 검사하므로 테스트 전체를 롤백 트랜잭션으로 감싸지 않는다.
@SpringBootTest(
    properties = [
        "proov.oauth.apple.client-ids=integration-client",
        "proov.oauth.kakao.client-ids=integration-client",
        "proov.oauth.google.client-ids=integration-client",
    ],
)
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration::class)
abstract class IntegrationSpec : FunSpec() {
    @Autowired
    private lateinit var database: JdbcTemplate

    init {
        beforeEach {
            // 이전 API 테스트가 커밋한 데이터를 전용 PostgreSQL 컨테이너에서만 비운다.
            val tableNames = database.queryForList(
                """
                    select tablename
                    from pg_tables
                    where schemaname = 'public'
                      and tablename <> 'flyway_schema_history'
                """.trimIndent(),
                String::class.java,
            )

            // 사용자 입력이 아닌 DB 카탈로그의 테이블명만 인용해 초기화한다.
            if (tableNames.isNotEmpty()) {
                database.execute("truncate table " + tableNames.joinToString(",") { "\"$it\"" })
            }
        }
    }

    companion object {
        // 위에서 세 제공자의 Client ID를 설정했으므로 설정 검증이 요구하는 소셜 연결 해제 키를 테스트용 가짜 값으로 채운다.
        @JvmStatic
        @DynamicPropertySource
        fun registerOAuthCredentials(
            registry: DynamicPropertyRegistry,
        ) {
            TestOAuthCredentials.register(registry)
        }
    }
}
