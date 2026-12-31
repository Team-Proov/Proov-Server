package proov.global.exception

import io.github.oshai.kotlinlogging.KotlinLogging
import io.github.oshai.kotlinlogging.Level
import io.micrometer.core.instrument.MeterRegistry
import org.hibernate.exception.ConstraintViolationException
import org.hibernate.exception.JDBCConnectionException
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.validation.FieldError
import org.springframework.web.HttpMediaTypeNotAcceptableException
import org.springframework.web.HttpMediaTypeNotSupportedException
import org.springframework.web.HttpRequestMethodNotSupportedException
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.MissingServletRequestParameterException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes
import org.springframework.web.method.annotation.HandlerMethodValidationException
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import org.springframework.web.servlet.HandlerMapping
import org.springframework.web.servlet.resource.NoResourceFoundException
import java.sql.SQLException
import java.sql.SQLNonTransientConnectionException
import java.sql.SQLTransientConnectionException
import org.springframework.web.ErrorResponse as SpringErrorResponse

private val log = KotlinLogging.logger {}

// MVC와 Security에서 전달한 예외를 같은 오류 응답으로 변환한다.
// 실패 횟수는 Spring Boot가 구성한 MeterRegistry에 기록해 /actuator/prometheus로 내보낸다.
@RestControllerAdvice
class GlobalExceptionHandler(
    private val meterRegistry: MeterRegistry,
) {
    // 첫 실패 전부터 Prometheus가 0을 수집할 수 있도록 정해진 코드만 미리 등록한다.
    // 요청마다 같은 태그로 카운터를 다시 찾지 않고 해당 코드의 카운터만 증가시킨다.
    private val failureCounters = ErrorCode.entries.associateWith { error ->
        meterRegistry.counter(API_ERRORS_METRIC, "code", error.name, "status", error.status.value().toString())
    }

    // 도메인에서 던진 커스텀 예외
    @ExceptionHandler(CustomException::class)
    fun handleCustomException(
        exception: CustomException,
    ): ResponseEntity<ErrorResponse> {
        return respond(exception, exception.errorCode)
    }

    // @RequestBody 검증 실패 (400)
    @ExceptionHandler(MethodArgumentNotValidException::class)
    fun handleMethodArgumentNotValidException(
        exception: MethodArgumentNotValidException,
    ): ResponseEntity<ErrorResponse> {
        return respond(
            exception,
            ErrorCode.INVALID_INPUT,
            exception.bindingResult.allErrors.associate { error ->
                val fieldError = error as? FieldError
                // 날짜나 숫자로 바꾸지 못한 값의 기본 메시지에는 내부 클래스 이름이 들어 있어 그대로 내보내지 않는다.
                val message = if (fieldError?.isBindingFailure == true) "올바른 형식이 아닙니다." else error.defaultMessage.orEmpty()
                (fieldError?.field ?: error.objectName) to message
            },
        )
    }

    // @RequestParam, @PathVariable 검증 실패 (400)
    @ExceptionHandler(HandlerMethodValidationException::class)
    fun handleHandlerMethodValidationException(
        exception: HandlerMethodValidationException,
    ): ResponseEntity<ErrorResponse> {
        return respond(
            exception,
            ErrorCode.INVALID_INPUT,
            exception.parameterValidationResults.associate { result ->
                result.methodParameter.parameterName.orEmpty() to result.resolvableErrors.joinToString { it.defaultMessage.orEmpty() }
            },
        )
    }

    // 요청 본문을 읽을 수 없음 (400)
    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun handleHttpMessageNotReadableException(
        exception: HttpMessageNotReadableException,
    ): ResponseEntity<ErrorResponse> {
        return respond(exception, ErrorCode.INVALID_INPUT)
    }

    // 요청 파라미터 타입 변환 실패 (400)
    @ExceptionHandler(MethodArgumentTypeMismatchException::class)
    fun handleMethodArgumentTypeMismatchException(
        exception: MethodArgumentTypeMismatchException,
    ): ResponseEntity<ErrorResponse> {
        return respond(
            exception,
            ErrorCode.INVALID_INPUT,
            mapOf(exception.name to "올바른 형식이 아닙니다."),
        )
    }

    // 필수 요청 파라미터 누락 (400)
    @ExceptionHandler(MissingServletRequestParameterException::class)
    fun handleMissingServletRequestParameterException(
        exception: MissingServletRequestParameterException,
    ): ResponseEntity<ErrorResponse> {
        return respond(
            exception,
            ErrorCode.INVALID_INPUT,
            mapOf(exception.parameterName to "필수 값입니다."),
        )
    }

    // 존재하지 않는 경로 (404)
    @ExceptionHandler(NoResourceFoundException::class)
    fun handleNoResourceFoundException(
        exception: NoResourceFoundException,
    ): ResponseEntity<ErrorResponse> {
        return respond(
            exception,
            ErrorCode.RESOURCE_NOT_FOUND,
            headers = exception.headers,
        )
    }

    // 지원하지 않는 HTTP 메서드 (405)
    @ExceptionHandler(HttpRequestMethodNotSupportedException::class)
    fun handleHttpRequestMethodNotSupportedException(
        exception: HttpRequestMethodNotSupportedException,
    ): ResponseEntity<ErrorResponse> {
        return respond(
            exception,
            ErrorCode.METHOD_NOT_ALLOWED,
            headers = exception.headers,
        )
    }

    // 지원하지 않는 Content-Type (415)
    @ExceptionHandler(HttpMediaTypeNotSupportedException::class)
    fun handleHttpMediaTypeNotSupportedException(
        exception: HttpMediaTypeNotSupportedException,
    ): ResponseEntity<ErrorResponse> {
        return respond(
            exception,
            ErrorCode.UNSUPPORTED_MEDIA_TYPE,
            headers = exception.headers,
        )
    }

    // Accept 헤더가 JSON을 거부한 경우에는 오류 본문도 JSON으로 쓸 수 없다.
    @ExceptionHandler(HttpMediaTypeNotAcceptableException::class)
    fun handleNotAcceptable(
        exception: HttpMediaTypeNotAcceptableException,
    ): ResponseEntity<Void> {
        recordFailure(exception, ErrorCode.NOT_ACCEPTABLE)

        return ResponseEntity.status(exception.statusCode).headers(exception.headers).build()
    }

    // Spring MVC 오류의 상태와 헤더를 유지하고, DB 연결 장애는 재시도할 수 있도록 503으로 응답한다.
    @ExceptionHandler(Exception::class)
    fun handleException(
        exception: Exception,
    ): ResponseEntity<ErrorResponse> {
        val frameworkError = exception as? SpringErrorResponse

        return if (frameworkError != null) {
            respond(
                exception,
                ErrorCode.from(frameworkError.statusCode),
                headers = frameworkError.headers,
            )
        } else {
            val errorCode = if (isDatabaseConnectionFailure(exception)) {
                ErrorCode.SERVICE_UNAVAILABLE
            } else {
                ErrorCode.INTERNAL_SERVER_ERROR
            }
            respond(exception, errorCode)
        }
    }

    private fun respond(
        exception: Exception,
        errorCode: BaseErrorCode,
        errors: Map<String, String> = emptyMap(),
        headers: HttpHeaders = HttpHeaders(),
    ): ResponseEntity<ErrorResponse> {
        recordFailure(exception, errorCode)

        return ResponseEntity.status(errorCode.status).headers(headers).body(
            ErrorResponse.from(
                errorCode,
                errors,
                data = (exception as? CustomException)?.data,
            ),
        )
    }

    // 실패는 응답을 만드는 이 경계에서 한 번만 기록하고 센다. 예외 메시지에는 토큰, 요청 입력값, DB 오류 상세가 섞일 수 있어
    // 오류 코드와 예외 타입, HTTP 메서드와 매핑 경로만 남기고, DB가 원인인 서버 오류에는 SQLState와 제약 이름을 더한다.
    private fun recordFailure(
        exception: Exception,
        errorCode: BaseErrorCode,
    ) {
        val request = (RequestContextHolder.getRequestAttributes() as? ServletRequestAttributes)?.request
        val statusCode = errorCode.status.value()
        val method = request?.method ?: "unknown"

        // 실제 URI 대신 매핑 패턴을 남겨 경로 변수의 ID나 쿼리 값이 로그에 섞이지 않게 한다.
        // 인증 필터에서 거절된 요청은 컨트롤러가 정해지기 전이라 패턴이 없다.
        val route = request?.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE)?.toString() ?: UNMAPPED_ROUTE

        val level = when {
            errorCode.status.is5xxServerError -> Level.ERROR

            // Access Token 만료는 앱이 재발급으로 이어 가는 정상 흐름이라 경고로 올리지 않는다.
            errorCode == ErrorCode.EXPIRED_TOKEN -> Level.INFO

            else -> Level.WARN
        }

        log.at(level) {
            // 구조화 필드를 출력하지 않는 local과 테스트 콘솔에서도 어떤 실패인지 보이도록 메시지에 요약을 넣는다.
            val summary = "API 요청 실패: $statusCode ${errorCode.code} $method $route"

            // 5xx만 원인을 한 번 모아 호출 스택과 DB 진단에 함께 쓴다. 예외 객체와 메시지는 기록하지 않는다.
            val databaseFields = if (level == Level.ERROR) {
                val causes = generateSequence<Throwable>(exception) { it.cause }
                    .take(MAX_LOGGED_CAUSES)
                    .distinct()
                    .toList()
                message = summary + "\n" + stackTraceWithoutMessages(causes)

                databaseDiagnostics(causes)
            } else {
                message = summary

                emptyMap()
            }

            // ECS가 예약한 error.* 이름을 쓰면 예외 객체를 함께 넘길 때 Spring Boot가 만드는 error 필드와 겹쳐
            // 그 로그 한 건이 출력되지 않는다. 직접 남기는 오류 필드는 proov.error 아래에 둔다.
            payload = mapOf(
                "event.action" to "api.request.failed",
                "proov.error.code" to errorCode.code,
                "proov.error.type" to exception.javaClass.name,
                "http.response.status_code" to statusCode,
                "http.request.method" to method,
                "http.route" to route,
            ) + databaseFields
        }

        // 미등록 프레임워크 오류에는 요청에서 온 문자열을 태그로 쓰지 않는다.
        val counter = if (errorCode is ErrorCode) {
            failureCounters.getValue(errorCode)
        } else {
            meterRegistry.counter(API_ERRORS_METRIC, "code", UNLISTED_ERROR_CODE, "status", statusCode.toString())
        }
        counter.increment()
    }

    // 예외와 원인 예외의 타입 이름과 호출 스택만 이어 붙인다. 원인 체인과 호출 스택이 길어도 로그 한 건이 끝없이 커지지 않게 개수를 제한한다.
    private fun stackTraceWithoutMessages(
        causes: List<Throwable>,
    ): String {
        return causes.joinToString("\nCaused by: ") { cause ->
            val frames = cause.stackTrace.take(MAX_LOGGED_FRAMES).joinToString("") { "\n\tat $it" }

            cause.javaClass.name + frames
        }
    }

    // 원인 체인의 SQLException에서 SQLState를, Hibernate 제약 위반 예외에서 제약 이름을 꺼낸다. 서버 오류 로그에서 쓴다.
    // 둘 다 DB가 정한 코드와 스키마 이름이라 저장값이 섞이지 않는다. 저장값이 들어가는 DB 오류 메시지는 남기지 않는다.
    private fun databaseDiagnostics(
        causes: List<Throwable>,
    ): Map<String, String> {
        val sqlState = causes.firstNotNullOfOrNull { (it as? SQLException)?.sqlState }
        val constraintName = causes.firstNotNullOfOrNull { (it as? ConstraintViolationException)?.constraintName }

        return buildMap {
            if (sqlState != null) {
                put("proov.db.sql_state", sqlState)
            }
            if (constraintName != null) {
                put("proov.db.constraint_name", constraintName)
            }
        }
    }

    // 인증·트랜잭션 예외로 감싸져 있어도 실제 DB 연결 장애이면 재시도 가능한 503으로 구분한다.
    private fun isDatabaseConnectionFailure(
        exception: Throwable,
    ): Boolean {
        // 드라이버나 프레임워크의 예외가 서로를 원인으로 참조해도 오류 응답 처리가 끝나야 한다.
        return generateSequence(exception) { it.cause }.take(MAX_INSPECTED_CAUSES).any { cause ->
            when (cause) {
                is DataAccessResourceFailureException,
                is JDBCConnectionException,
                is SQLTransientConnectionException,
                is SQLNonTransientConnectionException,
                -> true

                is SQLException -> cause.sqlState?.startsWith("08") == true

                else -> false
            }
        }
    }

    companion object {
        // Prometheus에는 proov_api_errors_total로 노출된다.
        private const val API_ERRORS_METRIC = "proov.api.errors"
        private const val UNLISTED_ERROR_CODE = "UNLISTED"
        private const val UNMAPPED_ROUTE = "unmapped"
        private const val MAX_INSPECTED_CAUSES = 32
        private const val MAX_LOGGED_CAUSES = 5
        private const val MAX_LOGGED_FRAMES = 100
    }
}
