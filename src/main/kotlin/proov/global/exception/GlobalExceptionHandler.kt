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
import org.springframework.web.method.annotation.HandlerMethodValidationException
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import org.springframework.web.multipart.MaxUploadSizeExceededException
import org.springframework.web.multipart.MultipartException
import org.springframework.web.servlet.resource.NoResourceFoundException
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

    // multipart 한도 초과 (413). 파일을 받는 API는 사진 업로드뿐이므로 컨트롤러에 닿기 전에 거절돼도 같은 사진 크기 안내로 응답한다.
    @ExceptionHandler(MaxUploadSizeExceededException::class)
    fun handleMaxUploadSizeExceededException(
        exception: MaxUploadSizeExceededException,
    ): ResponseEntity<ErrorResponse> {
        return respond(exception, ErrorCode.IMAGE_SIZE_EXCEEDED)
    }

    // multipart 본문을 읽을 수 없음 (400). 경계가 없거나 본문이 잘린 요청은 서버 오류가 아니라 입력 오류로 응답한다.
    // 한도 초과도 이 예외의 하위 타입이지만 더 구체적인 위 처리기가 먼저 받는다.
    @ExceptionHandler(MultipartException::class)
    fun handleMultipartException(
        exception: MultipartException,
    ): ResponseEntity<ErrorResponse> {
        return respond(exception, ErrorCode.INVALID_INPUT)
    }

    // Accept 헤더가 JSON을 거부한 경우에는 오류 본문도 JSON으로 쓸 수 없다.
    @ExceptionHandler(HttpMediaTypeNotAcceptableException::class)
    fun handleNotAcceptable(
        exception: HttpMediaTypeNotAcceptableException,
    ): ResponseEntity<Void> {
        log.warn("[{}] {}", ErrorCode.NOT_ACCEPTABLE.code, exception.javaClass.simpleName)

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
        when {
            errorCode.status.is5xxServerError -> log.error("[{}] {}", errorCode.code, exception.message, exception)

            exception is CustomException -> log.warn("[{}] {}", errorCode.code, exception.message)

            else -> log.warn("[{}] {} {}", errorCode.code, exception.javaClass.simpleName, errors.keys)
        }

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
