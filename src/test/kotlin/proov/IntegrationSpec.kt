package proov

import io.kotest.core.spec.style.FunSpec
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import

@SpringBootTest(properties = [
    "proov.oauth.apple.client-ids=integration-client",
    "proov.oauth.kakao.client-ids=integration-client",
    "proov.oauth.google.client-ids=integration-client",
])
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration::class)
abstract class IntegrationSpec : FunSpec()
