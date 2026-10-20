package kr.co.gscode.auth

import kr.co.gscode.auth.security.SecurityErrors
import kr.co.gscode.auth.user.controller.UserController
import kr.co.gscode.auth.user.controller.UserExceptionHandler
import kr.co.gscode.auth.user.service.UserService
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.transaction.CannotCreateTransactionException
import org.springframework.transaction.TransactionTimedOutException
import tools.jackson.databind.json.JsonMapper

class UserExceptionHandlerTests {
    @Test
    fun transactionStartFailureAndTimeoutReturnServiceUnavailable() {
        for (failure in listOf(
            CannotCreateTransactionException("synthetic connection failure"),
            TransactionTimedOutException("synthetic timeout"),
        )) {
            val service = mock(UserService::class.java)
            `when`(service.list("", null, 1, 20)).thenThrow(failure)
            val mvc =
                MockMvcBuilders
                    .standaloneSetup(UserController(service))
                    .setControllerAdvice(UserExceptionHandler(SecurityErrors(JsonMapper.builder().build())))
                    .build()
            mvc.get("/api/v1/users").andExpect {
                status { isServiceUnavailable() }
                jsonPath("$.error.code") { value("ERR-COMMON-08") }
                jsonPath("$.error.traceId") { isNotEmpty() }
                header { string("Cache-Control", "no-store") }
            }
        }
    }
}
