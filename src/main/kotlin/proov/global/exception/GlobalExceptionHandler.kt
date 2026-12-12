package proov.global.exception

import org.hibernate.exception.JDBCConnectionException
import org.slf4j.LoggerFactory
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
import proov.global.common.logging.forSafeLogging
import java.sql.SQLException
import java.sql.SQLNonTransientConnectionException
import java.sql.SQLTransientConnectionException
import org.springframework.web.ErrorResponse as SpringErrorResponse

// MVC와 Security에서 전달한 예외를 같은 오류 응답으로 변환한다.
@RestControllerAdvice
class GlobalExceptionHandler {
    private val log = LoggerFactory.getLogger(javaClass)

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
                ((error as? FieldError)?.field ?: error.objectName) to error.defaultMessage.orEmpty()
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
        log.atWarn().addKeyValue("event.action", "api.request.rejected")
            .addKeyValue("error.code", ErrorCode.NOT_ACCEPTABLE.code).log("지원하지 않는 응답 형식")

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
        // 오류는 응답을 만드는 경계에서 한 번 기록한다. 외부 응답과 입력값이 섞인 예외 메시지는 남기지 않는다.
        val event = when {
            errorCode.status.is5xxServerError -> log.atError().setCause(exception.forSafeLogging())
            errorCode == ErrorCode.EXPIRED_TOKEN -> log.atInfo()
            else -> log.atWarn()
        }
        val request = (RequestContextHolder.getRequestAttributes() as? ServletRequestAttributes)?.request
        event.addKeyValue("event.action", "api.request.failed")
            .addKeyValue("error.code", errorCode.code)
            .addKeyValue("error.type", exception.javaClass.name)
            .addKeyValue(
                "http.response.status_code",
                errorCode.status.value(),
            )
            .addKeyValue(
                "http.request.method",
                request?.method ?: "unknown",
            )
            // 실제 URI 대신 매핑 패턴만 남겨 경로의 회원 IDX나 쿼리 값이 로그에 섞이지 않게 한다.
            .addKeyValue(
                "http.route",
                request?.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE)?.toString() ?: "unmapped",
            )
            .log("API 요청 처리 실패")

        return ResponseEntity.status(errorCode.status).headers(headers).body(
            ErrorResponse.from(errorCode, errors, data = (exception as? CustomException)?.data),
        )
    }

    // 인증·트랜잭션 예외로 감싸져 있어도 실제 DB 연결 장애이면 재시도 가능한 503으로 구분한다.
    private fun isDatabaseConnectionFailure(
        exception: Throwable,
    ): Boolean {
        return generateSequence(exception) { it.cause }.any { cause ->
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
}
