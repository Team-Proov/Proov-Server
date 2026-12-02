package proov.global.exception

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.ThrowableProxyUtil
import ch.qos.logback.core.read.ListAppender
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.slf4j.MDC

class ExceptionLoggingTests {
    @Test
    fun authenticationFailuresAreLoggedOnceWithoutCredentials() {
        capture { events ->
            val response = GlobalExceptionHandler().handleCustomException(
                CustomException(ErrorCode.INVALID_ID_TOKEN, "id-token-secret", IllegalArgumentException("raw-secret")),
            )

            assertThat(response.statusCode.value()).isEqualTo(401)
            assertThat(events).hasSize(1)
            val event = events.single()
            assertThat(event.level).isEqualTo(Level.WARN)
            assertThat(event.formattedMessage).contains("INVALID_ID_TOKEN").doesNotContain("secret")
            assertThat(event.throwableProxy).isNull()
            assertThat(event.keyValuePairs.associate { it.key to it.value })
                .containsEntry("event.action", "http.request.failed")
                .containsEntry("http.response.status_code", 401)
        }
    }

    @Test
    fun providerFailuresKeepSafeStacksAndCorrelationIds() {
        MDC.putCloseable("traceId", "0123456789abcdef0123456789abcdef").use {
            capture { events ->
                GlobalExceptionHandler().handleCustomException(
                    CustomException(ErrorCode.SOCIAL_LOGIN_UNAVAILABLE, "client-secret", IllegalStateException("refresh-token")),
                )

                val event = events.single()
                assertThat(event.level).isEqualTo(Level.ERROR)
                assertThat(event.mdcPropertyMap["traceId"]).isEqualTo("0123456789abcdef0123456789abcdef")
                assertThat(ThrowableProxyUtil.asString(event.throwableProxy))
                    .contains("IllegalStateException")
                    .doesNotContain("client-secret", "refresh-token")
            }
        }
    }

    @Test
    fun expectedSignupBranchDoesNotLookLikeAServerFailure() {
        capture { events ->
            GlobalExceptionHandler().handleCustomException(CustomException(ErrorCode.SIGNUP_REQUIRED))

            assertThat(events.single().level).isEqualTo(Level.INFO)
            assertThat(events.single().throwableProxy).isNull()
        }
    }

    private fun capture(
        assertions: (List<ILoggingEvent>) -> Unit,
    ) {
        val logger = LoggerFactory.getLogger(GlobalExceptionHandler::class.java) as Logger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)
        try {
            assertions(appender.list)
        } finally {
            logger.detachAppender(appender)
            appender.stop()
        }
    }
}
