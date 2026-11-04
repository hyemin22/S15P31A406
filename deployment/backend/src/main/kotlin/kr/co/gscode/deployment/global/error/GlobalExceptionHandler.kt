package kr.co.gscode.deployment.global.error

import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.HttpMediaTypeNotSupportedException
import org.springframework.web.HttpRequestMethodNotSupportedException
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.MissingRequestHeaderException
import org.springframework.web.bind.MissingServletRequestParameterException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.method.annotation.HandlerMethodValidationException
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import org.springframework.web.multipart.MaxUploadSizeExceededException
import org.springframework.web.multipart.support.MissingServletRequestPartException
import org.springframework.web.servlet.NoHandlerFoundException
import org.springframework.web.servlet.resource.NoResourceFoundException
import java.util.UUID

/** 모든 예외를 API 명세의 오류 응답 형식(`{ "error": ... }`)으로 바꿉니다. */
@RestControllerAdvice
class GlobalExceptionHandler {
    private val log = LoggerFactory.getLogger(javaClass)

    /** 시작 이벤트 ID 같은 필수 내부 요청 헤더 누락은 입력 오류다. */
    @ExceptionHandler(MissingRequestHeaderException::class)
    fun handleMissingHeader(e: MissingRequestHeaderException): ResponseEntity<ErrorResponse> =
        respondInvalid(listOf(ErrorResponse.FieldError(e.headerName, REQUIRED_VALUE)))

    /** 다시 시도하면 되는 대기(ERR-SVC-05)는 진짜 실패와 구분되게 WARN 한 줄로 남긴다. 그 밖의 업무 오류는 로그 없이 응답한다. */
    @ExceptionHandler(BusinessException::class)
    fun handleBusiness(
        e: BusinessException,
        request: HttpServletRequest,
    ): ResponseEntity<ErrorResponse> {
        if (e.errorCode == ErrorCode.APP_LIFECYCLE_PENDING) {
            log.warn(
                "다시 시도할 대기 상태입니다. code={} path={} reason={}",
                e.errorCode.code,
                request.requestURI,
                e.fields?.joinToString { it.reason },
            )
        }
        return respond(e.errorCode, e.fields)
    }

    @ExceptionHandler(MethodArgumentNotValidException::class)
    fun handleInvalidBody(e: MethodArgumentNotValidException): ResponseEntity<ErrorResponse> =
        respondInvalid(
            e.bindingResult.fieldErrors.map {
                ErrorResponse.FieldError(it.field, it.defaultMessage ?: INVALID_VALUE)
            },
        )

    @ExceptionHandler(HandlerMethodValidationException::class)
    fun handleInvalidParameter(e: HandlerMethodValidationException): ResponseEntity<ErrorResponse> =
        respondInvalid(
            e.parameterValidationResults.flatMap { result ->
                val field = result.methodParameter.parameterName ?: UNKNOWN_FIELD
                result.resolvableErrors.map { ErrorResponse.FieldError(field, it.defaultMessage ?: INVALID_VALUE) }
            },
        )

    @ExceptionHandler(MissingServletRequestParameterException::class)
    fun handleMissingParameter(e: MissingServletRequestParameterException): ResponseEntity<ErrorResponse> =
        respondInvalid(listOf(ErrorResponse.FieldError(e.parameterName, REQUIRED_VALUE)))

    @ExceptionHandler(MethodArgumentTypeMismatchException::class)
    fun handleTypeMismatch(e: MethodArgumentTypeMismatchException): ResponseEntity<ErrorResponse> =
        respondInvalid(listOf(ErrorResponse.FieldError(e.name, INVALID_VALUE)))

    @ExceptionHandler(MissingServletRequestPartException::class)
    fun handleMissingPart(e: MissingServletRequestPartException): ResponseEntity<ErrorResponse> =
        respondInvalid(listOf(ErrorResponse.FieldError(e.requestPartName, REQUIRED_VALUE)))

    /** 올린 파일이 업로드 한도(spring.servlet.multipart, 100MB)를 넘었습니다. 문의 첨부(INQ-08)와 썸네일(PROJ-13)의 오류 코드를 경로로 고릅니다. */
    @ExceptionHandler(MaxUploadSizeExceededException::class)
    fun handleTooLarge(
        e: MaxUploadSizeExceededException,
        request: HttpServletRequest,
    ): ResponseEntity<ErrorResponse> =
        respond(
            if (request.requestURI.startsWith(
                    "/api/v1/inquiries/",
                )
            ) {
                ErrorCode.INQUIRY_ATTACHMENT_TOO_LARGE
            } else {
                ErrorCode.THUMBNAIL_TOO_LARGE
            },
        )

    /** 본문이 JSON이 아니거나, 필수 필드가 없거나, 열거형에 없는 값이 들어온 경우입니다. */
    @ExceptionHandler(HttpMessageNotReadableException::class, HttpMediaTypeNotSupportedException::class)
    fun handleUnreadableBody(e: Exception): ResponseEntity<ErrorResponse> = respond(ErrorCode.INVALID_REQUEST)

    /** 요청한 URL과 Method에 해당하는 API가 없으면 모두 ERR-COMMON-04로 응답합니다. */
    @ExceptionHandler(
        NoResourceFoundException::class,
        NoHandlerFoundException::class,
        HttpRequestMethodNotSupportedException::class,
    )
    fun handleNoEndpoint(e: Exception): ResponseEntity<ErrorResponse> = respond(ErrorCode.ENDPOINT_NOT_FOUND)

    /** 처리하지 못한 예외입니다. 응답의 traceId로 서버 로그를 찾을 수 있게 같은 값을 함께 남깁니다. */
    @ExceptionHandler(Exception::class)
    fun handleUnexpected(e: Exception): ResponseEntity<ErrorResponse> {
        val traceId =
            UUID
                .randomUUID()
                .toString()
                .replace("-", "")
                .take(TRACE_ID_LENGTH)
        log.error("처리하지 못한 예외 traceId={}", traceId, e)
        return respond(ErrorCode.INTERNAL_ERROR, traceId = traceId)
    }

    private fun respondInvalid(fields: List<ErrorResponse.FieldError>) = respond(ErrorCode.INVALID_REQUEST, fields)

    private fun respond(
        errorCode: ErrorCode,
        fields: List<ErrorResponse.FieldError>? = null,
        traceId: String? = null,
    ): ResponseEntity<ErrorResponse> = ResponseEntity.status(errorCode.status).body(ErrorResponse.of(errorCode, fields, traceId))

    private companion object {
        const val REQUIRED_VALUE = "필수 값입니다."
        const val INVALID_VALUE = "형식이 올바르지 않습니다."
        const val UNKNOWN_FIELD = "unknown"
        const val TRACE_ID_LENGTH = 10
    }
}
