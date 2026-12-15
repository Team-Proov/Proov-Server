package proov.lambda

import com.amazonaws.serverless.proxy.model.AwsProxyResponse
import com.amazonaws.serverless.proxy.model.HttpApiV2ProxyRequest
import com.amazonaws.serverless.proxy.spring.SpringBootLambdaContainerHandler
import com.amazonaws.services.lambda.runtime.Context
import com.zaxxer.hikari.HikariDataSource
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import org.springframework.boot.health.application.DiskSpaceHealthIndicator
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.core.io.support.PathMatchingResourcePatternResolver
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.context.support.WebApplicationContextUtils
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import proov.ProovServerApplication
import proov.domain.auth.service.RefreshTokenService
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.user.repository.UserRepository
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.Base64

class LambdaHandlerTest : FunSpec() {
    private val database = PostgreSQLContainer(DockerImageName.parse("postgres:17"))
    private val mapper = JsonMapper.builder().build()
    private val configDirectory = Files.createTempDirectory("proov-lambda-test-")
    private val configFile = configDirectory.resolve("application-lambda.yml")
    private lateinit var container: SpringBootLambdaContainerHandler<HttpApiV2ProxyRequest, AwsProxyResponse>

    init {
        beforeSpec {
            database.start()
            // 실제 배포처럼 외부 YML을 읽는다. 테스트 DB의 접속 정보는 시스템 속성으로만 전달한다.
            Files.writeString(
                configFile,
                """
                spring:
                  datasource:
                    hikari:
                      maximum-pool-size: 1
                      minimum-idle: 0
                      idle-timeout: 45000
                      max-lifetime: 900000
                  main:
                    banner-mode: "off"
                management:
                  health:
                    diskspace:
                      path: /tmp
                  endpoint:
                    health:
                      show-details: never
                """.trimIndent(),
            )
            System.setProperty("spring.config.additional-location", configFile.toUri().toString())
            System.setProperty("spring.datasource.url", database.jdbcUrl)
            System.setProperty("spring.datasource.username", database.username)
            System.setProperty("spring.datasource.password", database.password)
            System.setProperty("AWS_LAMBDA_FUNCTION_VERSION", "17")
            System.setProperty("AWS_LAMBDA_FUNCTION_NAME", "proov-dev-api")

            container = LambdaHandler.createContainer(ProovServerApplication::class.java)

            // Lambda 어댑터의 비동기 초기화가 끝나기 전에 빈을 조회하지 않도록 실제 요청으로 시작을 확인한다.
            invoke("GET", "/actuator/health").path("statusCode").asInt() shouldBe 200
        }

        afterSpec {
            if (::container.isInitialized) {
                (WebApplicationContextUtils.getRequiredWebApplicationContext(container.servletContext) as ConfigurableApplicationContext).close()
            }
            database.stop()
            listOf(
                "spring.datasource.url",
                "spring.datasource.username",
                "spring.datasource.password",
                "spring.config.additional-location",
                "AWS_LAMBDA_FUNCTION_VERSION",
                "AWS_LAMBDA_FUNCTION_NAME",
            ).forEach(System::clearProperty)
            Files.deleteIfExists(configFile)
            Files.deleteIfExists(configDirectory)
        }

        test("DB 풀 설정은 코드의 고정값 대신 외부 Lambda YML을 따른다") {
            val context = WebApplicationContextUtils.getRequiredWebApplicationContext(container.servletContext)
            val dataSource = context.getBean(HikariDataSource::class.java)

            dataSource.maximumPoolSize shouldBe 1
            dataSource.minimumIdle shouldBe 0
            dataSource.idleTimeout shouldBe 45000L
            dataSource.maxLifetime shouldBe 900000L
        }

        test("HTTP API 이벤트로 DB 상태를 확인하고 같은 실행 환경을 재사용한다") {
            repeat(2) {
                val response = invoke("GET", "/actuator/health")

                response.path("statusCode").asInt() shouldBe 200
                body(response).path("status").asString() shouldBe "UP"
                body(response).has("components") shouldBe false
            }
        }

        test("디스크 상태는 읽기 전용 코드 폴더 대신 외부 YML의 임시 저장 공간을 점검한다") {
            val context = WebApplicationContextUtils.getRequiredWebApplicationContext(container.servletContext)
            val health = context.getBean(DiskSpaceHealthIndicator::class.java).health()

            health.details["path"] shouldBe "/tmp"
            health.status.code shouldBe "UP"
        }

        test("Swagger 정적 파일의 UTF-8 문자를 변환하지 않고 원본 바이트 그대로 전달한다") {
            val resources = PathMatchingResourcePatternResolver(javaClass.classLoader)

            listOf("swagger-ui-bundle.js", "swagger-ui-standalone-preset.js", "swagger-ui.css").forEach { filename ->
                val resource = resources.getResources("classpath*:META-INF/resources/webjars/swagger-ui/*/$filename").single()
                val original = resource.inputStream.use { it.readBytes() }
                val response = invoke("GET", "/swagger-ui/$filename")
                val responseBody = response.path("body").asString()
                val bytes = if (response.path("isBase64Encoded").asBoolean()) Base64.getDecoder().decode(responseBody) else responseBody.toByteArray(Charsets.UTF_8)

                response.path("statusCode").asInt() shouldBe 200
                bytes.contentEquals(original) shouldBe true
            }
        }

        test("인증 없는 회원 조회는 기존 보안 필터에서 거절한다") {
            invoke("GET", "/api/v1/users/me").path("statusCode").asInt() shouldBe 401
        }

        test("Gateway가 실제 실행한 Lambda 버전을 상태 응답에 포함한다") {
            val response = invoke("GET", "/actuator/health")
            val versionHeader = response.path("headers").properties().first { it.key.equals("X-Proov-Lambda-Version", ignoreCase = true) }
            val functionHeader = response.path("headers").properties().first { it.key.equals("X-Proov-Lambda-Function", ignoreCase = true) }

            versionHeader.value.asString() shouldBe "17"
            functionHeader.value.asString() shouldBe "proov-dev-api"
        }

        test("JSON 요청을 컨트롤러로 전달하고 입력 검증 응답을 보존한다") {
            val response = invoke("POST", "/api/v1/auth/login", "{}")

            response.path("statusCode").asInt() shouldBe 400
            body(response).path("message").asString().isBlank() shouldBe false
        }

        test("실제 Access JWT와 한글 JSON을 전달해 모임을 생성한다") {
            val context = WebApplicationContextUtils.getRequiredWebApplicationContext(container.servletContext)
            val users = context.getBean(UserRepository::class.java)
            val tokens = context.getBean(RefreshTokenService::class.java)
            val transactions = context.getBean(TransactionTemplate::class.java)
            val accessToken = transactions.execute {
                val user = users.saveAndFlush(User.create(SocialProvider.KAKAO, "lambda-user", "람다회원"))

                tokens.issueTokens(user.id).accessToken
            }
            val response = invoke("POST", "/api/v1/groups", """{"name":"람다 모임"}""", accessToken)

            response.path("statusCode").asInt() shouldBe 201
            body(response).path("data").path("groupName").asString() shouldBe "람다 모임"
            body(response).path("data").path("inviteCode").asString().length shouldBe 8
        }

        test("Lambda에서는 주기적인 정리 작업을 등록하지 않는다") {
            val context = WebApplicationContextUtils.getRequiredWebApplicationContext(container.servletContext)

            context.getBeansOfType(ScheduledAnnotationBeanPostProcessor::class.java).size shouldBe 0
        }
    }

    private fun invoke(
        method: String,
        path: String,
        body: String? = null,
        accessToken: String? = null,
    ): JsonNode {
        val headers = mutableMapOf("host" to "localhost", "content-type" to "application/json", "x-forwarded-proto" to "https")

        // 인증이 필요한 요청만 기존 Security 필터가 읽는 Bearer 헤더를 추가한다.
        if (accessToken != null) {
            headers["authorization"] = "Bearer $accessToken"
        }

        val event = mapOf(
            "version" to "2.0",
            "routeKey" to "\$default",
            "rawPath" to path,
            "rawQueryString" to "",
            "headers" to headers,
            "body" to body,
            "isBase64Encoded" to false,
            "requestContext" to mapOf(
                "requestId" to "lambda-test",
                "stage" to "\$default",
                "domainName" to "localhost",
                "timeEpoch" to 0,
                "http" to mapOf(
                    "method" to method,
                    "path" to path,
                    "protocol" to "HTTP/1.1",
                    "sourceIp" to "127.0.0.1",
                    "userAgent" to "test",
                ),
            ),
        )
        val output = ByteArrayOutputStream()
        container.proxyStream(mapper.writeValueAsBytes(event).inputStream(), output, mockk<Context>(relaxed = true))

        return mapper.readTree(output.toByteArray())
    }

    private fun body(response: JsonNode): JsonNode {
        val rawBody = response.path("body").asString()
        val content = if (response.path("isBase64Encoded").asBoolean()) Base64.getDecoder().decode(rawBody).decodeToString() else rawBody

        return mapper.readTree(content)
    }
}
