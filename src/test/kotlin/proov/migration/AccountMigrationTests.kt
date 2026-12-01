package proov.migration

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.core.io.ClassPathResource
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator
import org.springframework.jdbc.core.JdbcTemplate
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

class AccountMigrationTests {
    @Test
    fun existingUserDataSurvivesMigrationAndRerun() {
        PostgreSQLContainer(DockerImageName.parse("postgres:17")).use { postgres ->
            postgres.start()
            val dataSource = DriverManagerDataSource(postgres.jdbcUrl, postgres.username, postgres.password)
            val jdbc = JdbcTemplate(dataSource)
            jdbc.execute("create table users (id varchar(13) primary key, social_provider varchar(10) not null, social_id varchar(255) not null, created_at timestamptz not null, updated_at timestamptz not null, constraint uk_users_social_account unique (social_provider, social_id))")
            jdbc.update("insert into users values ('0ABCDEFGHJKMN', 'KAKAO', 'existing-account', now(), now())")
            jdbc.execute("create table refresh_tokens (id varchar(13) primary key, user_id varchar(13) not null, token_hash varchar(64) not null unique, expires_at timestamptz not null, created_at timestamptz not null, updated_at timestamptz not null)")
            jdbc.update("insert into refresh_tokens values ('0ABCDEFGHJKMP', '0ABCDEFGHJKMN', repeat('a',64), now() + interval '30 days', now(), now())")
            val migration = ResourceDatabasePopulator(ClassPathResource("db/manual/20261129_account_lifecycle.sql"))
            migration.execute(dataSource)
            migration.execute(dataSource)
            val hardening = ResourceDatabasePopulator(ClassPathResource("db/manual/20261130_social_auth_hardening.sql"))
            hardening.execute(dataSource)
            hardening.execute(dataSource)
            assertThat(jdbc.queryForObject("select col_description('social_unlink_tasks'::regclass, attnum) from pg_attribute where attrelid = 'social_unlink_tasks'::regclass and attname = 'lease_token'", String::class.java)).isEqualTo("작업 임대 ID")
            assertThat(jdbc.queryForObject("select social_id from users", String::class.java)).isEqualTo("existing-account")
            assertThat(jdbc.queryForObject("select nickname from users", String::class.java)).isNotBlank()
            assertThat(jdbc.queryForObject("select count(*) from refresh_tokens", Int::class.java)).isEqualTo(1)
            assertThat(jdbc.queryForObject("select family_id from refresh_tokens", String::class.java)).isEqualTo("0ABCDEFGHJKMP")
            assertThat(jdbc.queryForObject("select character_maximum_length from information_schema.columns where table_name = 'users' and column_name = 'id'", Int::class.java)).isEqualTo(13)
        }
    }
}
