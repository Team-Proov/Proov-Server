package proov.global.exception

import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.validation.FieldError
import org.springframework.web.ErrorResponse as SpringErrorResponse
import org.springframework.web.HttpMediaTypeNotAcceptableException
import org.springframework.web.HttpMediaTypeNotSupportedException
import org.springframework.web.HttpRequestMethodNotSupportedException
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.MissingServletRequestParameterException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.method.annotation.HandlerMethodValidationException
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import org.springframework.web.servlet.resource.NoResourceFoundException
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes
import org.springframework.web.servlet.HandlerMapping
import proov.global.common.logging.forSafeLogging
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.transaction.CannotCreateTransactionException

// MVC와 Security에서 전달한 예외의 공통 응답과 실패 로그를 한곳에서 처리한다.
@RestControllerAdvice
class GlobalExceptionHandler {
    private val log = LoggerFactory.getLogger(javaClass)

    // 저장소 연결 실패는 잘못된 로그인으로 오인하지 않도록 재시도 가능한 503으로 구분한다.
    @ExceptionHandler(DataAccessResourceFailureException::class, CannotCreateTransactionException::class)
    fun handleStorageUnavailable(
        exception: Exception,
    ): ResponseEntity<ErrorResponse> {
        return respond(exception, ErrorCode.AUTH_STORAGE_UNAVAILABLE)
    }

    // 도메인에서 던진 커스텀 예외
    @ExceptionHandler(CustomException::class)
    fun handleCustomException(
        exception: CustomException,
    ): ResponseEntity<ErrorResponse> = respond(exception, exception.errorCode)

    // @RequestBody 검증 실패 (400)
    @ExceptionHandler(MethodArgumentNotValidException::class)
    fun handleMethodArgumentNotValidException(
        exception: MethodArgumentNotValidException,
    ): ResponseEntity<ErrorResponse> =
        respond(
            exception,
            ErrorCode.INVALID_INPUT,
            exception.bindingResult.allErrors.associate { error ->
                ((error as? FieldError)?.field ?: error.objectName) to error.defaultMessage.orEmpty()
            },
        )

    // @RequestParam, @PathVariable 검증 실패 (400)
    @ExceptionHandler(HandlerMethodValidationException::class)
    fun handleHandlerMethodValidationException(
        exception: HandlerMethodValidationException,
    ): ResponseEntity<ErrorResponse> =
        respond(
            exception,
            ErrorCode.INVALID_INPUT,
            exception.parameterValidationResults.associate { result ->
                result.methodParameter.parameterName.orEmpty() to result.resolvableErrors.joinToString { it.defaultMessage.orEmpty() }
            },
        )

    // 요청 본문을 읽을 수 없음 (400)
    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun handleHttpMessageNotReadableException(
        exception: HttpMessageNotReadableException,
    ): ResponseEntity<ErrorResponse> =
        respond(exception, ErrorCode.INVALID_INPUT)

    // 요청 파라미터 타입 변환 실패 (400)
    @ExceptionHandler(MethodArgumentTypeMismatchException::class)
    fun handleMethodArgumentTypeMismatchException(
        exception: MethodArgumentTypeMismatchException,
    ): ResponseEntity<ErrorResponse> =
        respond(exception, ErrorCode.INVALID_INPUT, mapOf(exception.name to "올바른 형식이 아닙니다."))

    // 필수 요청 파라미터 누락 (400)
    @ExceptionHandler(MissingServletRequestParameterException::class)
    fun handleMissingServletRequestParameterException(
        exception: MissingServletRequestParameterException,
    ): ResponseEntity<ErrorResponse> =
        respond(exception, ErrorCode.INVALID_INPUT, mapOf(exception.parameterName to "필수 값입니다."))

    // 존재하지 않는 경로 (404)
    @ExceptionHandler(NoResourceFoundException::class)
    fun handleNoResourceFoundException(
        exception: NoResourceFoundException,
    ): ResponseEntity<ErrorResponse> =
        respond(exception, ErrorCode.RESOURCE_NOT_FOUND, headers = exception.headers)

    // 지원하지 않는 HTTP 메서드 (405)
    @ExceptionHandler(HttpRequestMethodNotSupportedException::class)
    fun handleHttpRequestMethodNotSupportedException(
        exception: HttpRequestMethodNotSupportedException,
    ): ResponseEntity<ErrorResponse> =
        respond(exception, ErrorCode.METHOD_NOT_ALLOWED, headers = exception.headers)

    // 지원하지 않는 Content-Type (415)
    @ExceptionHandler(HttpMediaTypeNotSupportedException::class)
    fun handleHttpMediaTypeNotSupportedException(
        exception: HttpMediaTypeNotSupportedException,
    ): ResponseEntity<ErrorResponse> =
        respond(exception, ErrorCode.UNSUPPORTED_MEDIA_TYPE, headers = exception.headers)

    // Accept 헤더가 JSON을 거부한 경우에는 오류 본문도 JSON으로 쓸 수 없다.
    @ExceptionHandler(HttpMediaTypeNotAcceptableException::class)
    fun handleNotAcceptable(
        exception: HttpMediaTypeNotAcceptableException,
    ): ResponseEntity<Void> {
        logFailure(exception, ErrorCode.NOT_ACCEPTABLE, emptyMap())
        return ResponseEntity.status(exception.statusCode).headers(exception.headers).build()
    }

    // Spring MVC 예외의 상태 코드와 응답 헤더를 유지하고, 나머지는 500으로 처리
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
            respond(exception, ErrorCode.INTERNAL_SERVER_ERROR)
        }
    }

    private fun respond(
        exception: Exception,
        errorCode: BaseErrorCode,
        errors: Map<String, String> = emptyMap(),
        headers: HttpHeaders = HttpHeaders(),
    ): ResponseEntity<ErrorResponse> {
        // 실패는 응답을 만드는 경계에서 한 번만 기록하고 검증기나 보안 핸들러에서 중복으로 남기지 않는다.
        logFailure(exception, errorCode, errors)
        return ResponseEntity.status(errorCode.status).headers(headers).body(ErrorResponse.of(errorCode, errors))
    }

    private fun logFailure(
        exception: Exception,
        errorCode: BaseErrorCode,
        errors: Map<String, String>,
    ) {
        val event = when {
            errorCode.status.is5xxServerError -> log.atError().setCause(exception.forSafeLogging())
            errorCode.status.value() == 401 || errorCode.status.value() == 403 -> log.atWarn()
            else -> log.atInfo()
        }
        val request = (RequestContextHolder.getRequestAttributes() as? ServletRequestAttributes)?.request

        // 원본 URL, 쿼리, 본문과 예외 메시지는 제외한다. traceId와 spanId는 기존 Micrometer MDC를 사용한다.
        event.addKeyValue("event.action", "http.request.failed")
            .addKeyValue("error.code", errorCode.code)
            .addKeyValue("http.response.status_code", errorCode.status.value())
            .addKeyValue("http.request.method", request?.method ?: "unknown")
            .addKeyValue("http.route", request?.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE) ?: "unmapped")
            .addKeyValue("error.type", exception.javaClass.name)
            .addKeyValue("error.cause_type", exception.cause?.javaClass?.name)
            .addKeyValue("error.fields", errors.keys.sorted())
            .log("요청 처리 실패 code={}", errorCode.code)
    }
}
