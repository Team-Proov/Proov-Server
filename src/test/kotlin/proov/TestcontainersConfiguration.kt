package proov

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.security.SecureRandom
import java.util.Base64

@TestConfiguration(proxyBeanMethods = false)
class TestcontainersConfiguration {

    @Bean
    @ServiceConnection
    fun postgresContainer(): PostgreSQLContainer {
        val passwordBytes = ByteArray(32)
        SecureRandom().nextBytes(passwordBytes)
        return PostgreSQLContainer(DockerImageName.parse("postgres:17"))
            .withPassword(Base64.getUrlEncoder().withoutPadding().encodeToString(passwordBytes))
            .withInitScript("db/legacy-auth.sql")
    }
}
