package proov.global.exception

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.github.oshai.kotlinlogging.KotlinLogging
import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.hibernate.exception.ConstraintViolationException
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.logging.logback.StructuredLogEncoder
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpHeaders
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.oauth2.jose.jws.MacAlgorithm
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import proov.common.IntegrationSpec
import tools.jackson.databind.json.JsonMapper
import java.sql.SQLException
import java.time.Instant

@ApplyExtension(SpringExtension::class)
class ApiFailureLogTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jwtEncoder: JwtEncoder,
    @Autowired private val exceptionHandler: GlobalExceptionHandler,
    @Autowired private val jsonMapper: JsonMapper,
) : IntegrationSpec() {
    init {
        context("API 실패 로그") {
            test("도메인 오류는 경고 수준으로 오류 코드와 매핑 경로 패턴을 한 번만 남긴다") {
                val logs = captureLogs(GlobalExceptionHandler::class.java) {
                    getAsUser("/test/failures/$FAILURE_ID/conflict").status shouldBe 409
                }

                val log = logs.single()
                log.level shouldBe Level.WARN
                log.throwableProxy shouldBe null
                log.formattedMessage shouldBe "API 요청 실패: 409 CONFLICT GET /test/failures/{failureId}/conflict"
                log.keyValuePairs.associate { it.key to it.value } shouldBe mapOf(
                    "event.action" to "api.request.failed",
                    "proov.error.code" to "CONFLICT",
                    "proov.error.type" to CustomException::class.java.name,
                    "http.response.status_code" to 409,
                    "http.request.method" to "GET",
                    "http.route" to "/test/failures/{failureId}/conflict",
                )
            }

            test("dev와 prod가 쓰는 ECS 형식에서는 남긴 값이 JSON 필드로 출력된다") {
                val logs = captureLogs(GlobalExceptionHandler::class.java) {
                    getAsUser("/test/failures/$FAILURE_ID/conflict").status shouldBe 409
                }

                val ecsLine = encodeAsEcs(logs.single())
                val ecsLog = jsonMapper.readTree(ecsLine)
                ecsLog.path("log").path("level").asString() shouldBe "WARN"
                ecsLog.path("log").path("logger").asString() shouldBe GlobalExceptionHandler::class.java.name
                ecsLog.path("event").path("action").asString() shouldBe "api.request.failed"
                ecsLog.path("proov").path("error").path("code").asString() shouldBe "CONFLICT"
                ecsLog.path("proov").path("error").path("type").asString() shouldBe CustomException::class.java.name
                ecsLog.path("http").path("response").path("status_code").asInt() shouldBe 409
                ecsLog.path("http").path("request").path("method").asString() shouldBe "GET"
                ecsLog.path("http").path("route").asString() shouldBe "/test/failures/{failureId}/conflict"
                ecsLine.shouldNotContain(FAILURE_ID)
                ecsLine.shouldNotContain(SECRET_DETAIL)
            }

            test("만료된 Access Token은 정상 흐름이라 정보 수준으로 남기고 토큰 원문은 남기지 않는다") {
                val expiredToken = expiredAccessToken()

                val logs = captureLogs(GlobalExceptionHandler::class.java) {
                    getWithToken("/test/me", expiredToken).status shouldBe 401
                }

                val log = logs.single()
                log.level shouldBe Level.INFO
                log.keyValuePairs.associate { it.key to it.value } shouldBe mapOf(
                    "event.action" to "api.request.failed",
                    "proov.error.code" to "EXPIRED_TOKEN",
                    "proov.error.type" to CustomException::class.java.name,
                    "http.response.status_code" to 401,
                    "http.request.method" to "GET",
                    "http.route" to "unmapped",
                )
                encodeAsEcs(log).shouldNotContain(expiredToken)
            }

            test("검증에 실패한 토큰은 경고 수준으로 남기고 토큰 원문은 남기지 않는다") {
                val logs = captureLogs(GlobalExceptionHandler::class.java) {
                    getWithToken("/test/me", SECRET_TOKEN).status shouldBe 401
                }

                val log = logs.single()
                log.level shouldBe Level.WARN
                log.keyValuePairs.associate { it.key to it.value }["proov.error.code"] shouldBe "INVALID_TOKEN"
                log.throwableProxy shouldBe null
                encodeAsEcs(log).shouldNotContain(SECRET_TOKEN)
            }

            test("서버 오류는 오류 수준으로 호출 스택을 남기되 예외 메시지는 원인 예외까지 모두 뺀다") {
                val logs = captureLogs(GlobalExceptionHandler::class.java) {
                    getAsUser("/test/failures/$FAILURE_ID/server-error").status shouldBe 500
                }

                val log = logs.single()
                log.level shouldBe Level.ERROR
                log.keyValuePairs.associate { it.key to it.value } shouldBe mapOf(
                    "event.action" to "api.request.failed",
                    "proov.error.code" to "INTERNAL_SERVER_ERROR",
                    "proov.error.type" to IllegalStateException::class.java.name,
                    "http.response.status_code" to 500,
                    "http.request.method" to "GET",
                    "http.route" to "/test/failures/{failureId}/server-error",
                )
                log.throwableProxy shouldBe null
                val messageLines = log.formattedMessage.lines()
                messageLines[0] shouldBe "API 요청 실패: 500 INTERNAL_SERVER_ERROR GET /test/failures/{failureId}/server-error"
                messageLines[1] shouldBe IllegalStateException::class.java.name
                messageLines[2].shouldContain("at ${ApiFailureProbeController::class.java.name}.serverError")
                messageLines.shouldContain("Caused by: ${SQLException::class.java.name}")
                log.formattedMessage.shouldNotContain(SECRET_DETAIL)
                log.formattedMessage.shouldNotContain(SECRET_DATABASE_DETAIL)
                log.formattedMessage.shouldNotContain(FAILURE_ID)
            }

            test("서버 오류 로그도 ECS 형식으로 출력되고 오류 코드와 예외 타입은 proov.error 필드에 담긴다") {
                val logs = captureLogs(GlobalExceptionHandler::class.java) {
                    getAsUser("/test/failures/$FAILURE_ID/server-error").status shouldBe 500
                }

                // 예외 객체를 넘기지 않으므로 예외 메시지를 담는 ECS의 error 필드도 생기지 않는다.
                val ecsLine = encodeAsEcs(logs.single())
                val ecsLog = jsonMapper.readTree(ecsLine)
                ecsLog.path("error").isMissingNode shouldBe true
                ecsLog.path("log").path("level").asString() shouldBe "ERROR"
                ecsLog.path("proov").path("error").path("code").asString() shouldBe "INTERNAL_SERVER_ERROR"
                ecsLog.path("proov").path("error").path("type").asString() shouldBe IllegalStateException::class.java.name
                ecsLog.path("message").asString().shouldContain("Caused by: ${SQLException::class.java.name}")
                ecsLine.shouldNotContain(SECRET_DETAIL)
                ecsLine.shouldNotContain(SECRET_DATABASE_DETAIL)
            }

            test("DB 제약 위반으로 난 서버 오류는 SQLState와 제약 이름만 덧붙이고 DB 오류 메시지는 남기지 않는다") {
                val logs = captureLogs(GlobalExceptionHandler::class.java) {
                    getAsUser("/test/failures/$FAILURE_ID/constraint-violation").status shouldBe 500
                }

                val log = logs.single()
                val fields = log.keyValuePairs.associate { it.key to it.value }
                fields["proov.db.sql_state"] shouldBe UNIQUE_VIOLATION_SQL_STATE
                fields["proov.db.constraint_name"] shouldBe PROBE_CONSTRAINT_NAME
                val ecsLine = encodeAsEcs(log)
                val ecsDatabase = jsonMapper.readTree(ecsLine).path("proov").path("db")
                ecsDatabase.path("sql_state").asString() shouldBe UNIQUE_VIOLATION_SQL_STATE
                ecsDatabase.path("constraint_name").asString() shouldBe PROBE_CONSTRAINT_NAME
                ecsLine.shouldNotContain(SECRET_DETAIL)
                ecsLine.shouldNotContain(SECRET_DATABASE_DETAIL)
            }

            test("원인 예외가 서로를 참조해도 응답과 로그를 한 번만 만들고 DB 상세는 숨긴다") {
                val failure = IllegalStateException(SECRET_DETAIL)
                val databaseError = SQLException(SECRET_DATABASE_DETAIL, UNIQUE_VIOLATION_SQL_STATE)
                failure.initCause(databaseError)
                databaseError.initCause(failure)

                val logs = captureLogs(GlobalExceptionHandler::class.java) {
                    exceptionHandler.handleException(failure).statusCode.value() shouldBe 500
                }

                val log = logs.single()
                val fields = log.keyValuePairs.associate { it.key to it.value }
                fields["proov.db.sql_state"] shouldBe UNIQUE_VIOLATION_SQL_STATE
                log.formattedMessage.lineSequence().count { it.startsWith("Caused by: ") } shouldBe 1
                log.formattedMessage.shouldNotContain(SECRET_DETAIL)
                log.formattedMessage.shouldNotContain(SECRET_DATABASE_DETAIL)
            }

            test("DB 오류 상세와 SQL 바인딩값을 찍는 Hibernate 로그는 꺼 둔다") {
                val databaseErrorLogger = LoggerFactory.getLogger("org.hibernate.orm.jdbc.error") as Logger
                val bindingLogger = LoggerFactory.getLogger("org.hibernate.orm.jdbc.bind") as Logger

                databaseErrorLogger.effectiveLevel shouldBe Level.OFF
                bindingLogger.effectiveLevel shouldBe Level.OFF
            }
        }

        context("kotlin-logging 로거") {
            test("꺼진 수준의 로그는 메시지와 필드를 만들지 않는다") {
                val probeLog = KotlinLogging.logger(LAZY_PROBE_LOGGER)
                (LoggerFactory.getLogger(LAZY_PROBE_LOGGER) as Logger).level = Level.WARN
                var evaluatedCount = 0

                val logs = captureLogs(LAZY_PROBE_LOGGER) {
                    probeLog.info {
                        evaluatedCount++
                        "기록되지 않는 메시지"
                    }
                    probeLog.atInfo {
                        evaluatedCount++
                        message = "기록되지 않는 메시지"
                    }
                    probeLog.warn {
                        evaluatedCount++
                        "기록되는 메시지"
                    }
                }

                evaluatedCount shouldBe 1
                logs.single().formattedMessage shouldBe "기록되는 메시지"
            }

            test("넘긴 예외는 원인 예외와 함께 로그에 전달된다") {
                val probeLog = KotlinLogging.logger(LAZY_PROBE_LOGGER)
                val exception = IllegalStateException("바깥 예외", SQLException("원인 예외"))

                val logs = captureLogs(LAZY_PROBE_LOGGER) {
                    probeLog.error(exception) { "예외와 함께 남기는 메시지" }
                    probeLog.atError {
                        message = "필드와 함께 남기는 메시지"
                        cause = exception
                        payload = mapOf("event.action" to "probe")
                    }
                }

                logs.map { it.throwableProxy.message } shouldBe listOf("바깥 예외", "바깥 예외")
                logs.map { it.throwableProxy.cause.className } shouldBe listOf(SQLException::class.java.name, SQLException::class.java.name)
                logs.last().keyValuePairs.associate { it.key to it.value } shouldBe mapOf("event.action" to "probe")
            }

            test("proov.error 필드는 예외 객체를 함께 넘겨도 ECS의 error 필드와 겹치지 않고 출력된다") {
                val probeLog = KotlinLogging.logger(LAZY_PROBE_LOGGER)

                val logs = captureLogs(LAZY_PROBE_LOGGER) {
                    probeLog.atError {
                        message = "예외와 오류 필드를 함께 남기는 메시지"
                        cause = IllegalStateException("바깥 예외")
                        payload = mapOf("proov.error.code" to "INTERNAL_SERVER_ERROR")
                    }
                }

                val ecsLog = jsonMapper.readTree(encodeAsEcs(logs.single()))
                ecsLog.path("error").path("type").asString() shouldBe IllegalStateException::class.java.name
                ecsLog.path("proov").path("error").path("code").asString() shouldBe "INTERNAL_SERVER_ERROR"
            }
        }
    }

    private fun getAsUser(
        path: String,
    ): MockHttpServletResponse {
        return mockMvc.get(path) {
            with(jwt().jwt { it.subject("log-test-user") })
        }.andReturn().response
    }

    private fun getWithToken(
        path: String,
        token: String,
    ): MockHttpServletResponse {
        return mockMvc.get(path) {
            header(HttpHeaders.AUTHORIZATION, "Bearer $token")
        }.andReturn().response
    }

    // 만료 검사는 세션 조회보다 먼저 일어나므로 회원과 세션을 저장하지 않아도 만료 오류가 난다.
    private fun expiredAccessToken(): String {
        val claims = JwtClaimsSet.builder()
            .issuer("proov")
            .subject("log-test-user")
            .issuedAt(Instant.now().minusSeconds(7200))
            .expiresAt(Instant.now().minusSeconds(3600))
            .build()
        val header = JwsHeader.with(MacAlgorithm.HS256).build()

        return jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).tokenValue
    }

    private fun captureLogs(
        loggerClass: Class<*>,
        operation: () -> Unit,
    ): List<ILoggingEvent> {
        return captureLogs(loggerClass.name, operation)
    }

    // 지정한 로거에 남은 기록만 모은다. 실패해도 다음 테스트에 수집기가 남지 않게 떼어 낸다.
    private fun captureLogs(
        loggerName: String,
        operation: () -> Unit,
    ): List<ILoggingEvent> {
        val logger = LoggerFactory.getLogger(loggerName) as Logger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)
        try {
            operation()

            return appender.list.toList()
        } finally {
            logger.detachAppender(appender)
            appender.stop()
        }
    }

    // dev와 prod의 콘솔 출력(logging.structured.format.console=ecs)에 쓰이는 Spring Boot 인코더로 실제 JSON 한 줄을 만든다.
    private fun encodeAsEcs(
        event: ILoggingEvent,
    ): String {
        val encoder = StructuredLogEncoder()
        encoder.context = LoggerFactory.getILoggerFactory() as LoggerContext
        encoder.setFormat("ecs")
        encoder.start()
        try {
            return String(encoder.encode(event), Charsets.UTF_8)
        } finally {
            encoder.stop()
        }
    }

    companion object {
        private const val FAILURE_ID = "0KZ8Q3V7R2M4T"
        private const val SECRET_TOKEN = "token-must-not-be-logged"
        private const val LAZY_PROBE_LOGGER = "proov.test.lazy-log-probe"
    }
}

private const val SECRET_DETAIL = "detail-must-not-be-logged"
private const val SECRET_DATABASE_DETAIL = "database-detail-must-not-be-logged"
private const val UNIQUE_VIOLATION_SQL_STATE = "23505"
private const val PROBE_CONSTRAINT_NAME = "uk_probe_value"

// 운영 API를 건드리지 않고 경로 변수가 있는 경로에서 도메인 오류와 서버 오류를 일으킨다.
@RestController
class ApiFailureProbeController {
    @GetMapping("/test/failures/{failureId}/conflict")
    fun conflict(
        @PathVariable failureId: String,
    ): Nothing {
        throw CustomException(ErrorCode.CONFLICT, "$SECRET_DETAIL $failureId")
    }

    @GetMapping("/test/failures/{failureId}/server-error")
    fun serverError(
        @PathVariable failureId: String,
    ): Nothing {
        throw IllegalStateException("$SECRET_DETAIL $failureId", SQLException(SECRET_DATABASE_DETAIL))
    }

    // Spring이 번역한 제약 위반 예외 안에 Hibernate 예외와 드라이버의 SQLException이 차례로 들어 있는 모양을 만든다.
    @GetMapping("/test/failures/{failureId}/constraint-violation")
    fun constraintViolation(
        @PathVariable failureId: String,
    ): Nothing {
        val databaseError = SQLException(SECRET_DATABASE_DETAIL, UNIQUE_VIOLATION_SQL_STATE)
        val constraintViolation = ConstraintViolationException(
            SECRET_DATABASE_DETAIL,
            databaseError,
            PROBE_CONSTRAINT_NAME,
        )

        throw DataIntegrityViolationException("$SECRET_DETAIL $failureId", constraintViolation)
    }
}
