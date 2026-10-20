package kr.co.gscode.auth.user.controller

import jakarta.servlet.http.HttpServletResponse
import kr.co.gscode.auth.security.SecurityErrors
import kr.co.gscode.auth.user.service.UserException
import org.springframework.dao.DataAccessException
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.transaction.CannotCreateTransactionException
import org.springframework.transaction.TransactionTimedOutException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException

@RestControllerAdvice(assignableTypes = [UserController::class])
class UserExceptionHandler(
    private val errors: SecurityErrors,
) {
    @ExceptionHandler(UserException::class)
    fun business(
        exception: UserException,
        response: HttpServletResponse,
    ) {
        val fields = exception.field?.let { listOf(mapOf("field" to it, "reason" to exception.message)) }.orEmpty()
        errors.write(response, exception.status, exception.code, exception.message, fields)
    }

    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun invalid(response: HttpServletResponse) {
        errors.write(response, 400, "ERR-COMMON-01", "요청 값이 올바르지 않습니다.", listOf(mapOf("field" to "body", "reason" to "필수 요청 형식을 확인해 주세요.")))
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException::class)
    fun invalidParameter(
        exception: MethodArgumentTypeMismatchException,
        response: HttpServletResponse,
    ) {
        val code = if (exception.name == "role") "ERR-USER-02" else "ERR-COMMON-01"
        errors.write(response, 400, code, "요청 값이 올바르지 않습니다.", listOf(mapOf("field" to exception.name, "reason" to "지원하지 않는 값입니다.")))
    }

    @ExceptionHandler(DataAccessException::class, CannotCreateTransactionException::class, TransactionTimedOutException::class)
    fun unavailable(response: HttpServletResponse) {
        errors.write(response, 503, "ERR-COMMON-08", "사용자 저장소 작업을 처리할 수 없습니다.")
    }
}
