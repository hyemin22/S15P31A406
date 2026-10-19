package kr.co.gscode.deployment.global.error

import jakarta.validation.Valid
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.NotBlank
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

class GlobalExceptionHandlerTest {
    private val mockMvc =
        MockMvcBuilders
            .standaloneSetup(TestController())
            .setControllerAdvice(GlobalExceptionHandler())
            .build()

    @Test
    fun `BusinessException은 오류 코드의 상태와 메시지로 응답한다`() {
        mockMvc.get("/test/business").andExpect {
            status { isUnauthorized() }
            jsonPath("$.error.code") { value("ERR-COMMON-02") }
            jsonPath("$.error.message") { value("로그인이 필요합니다.") }
            jsonPath("$.error.fields") { doesNotExist() }
            jsonPath("$.error.traceId") { doesNotExist() }
        }
    }

    @Test
    fun `본문 검증에 실패하면 400과 함께 문제가 된 필드를 담는다`() {
        mockMvc
            .post("/test/body") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"name": " "}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("ERR-COMMON-01") }
                jsonPath("$.error.fields[0].field") { value("name") }
                jsonPath("$.error.fields[0].reason") { value("필수 값입니다.") }
            }
    }

    @Test
    fun `JSON이 아닌 본문은 400으로 응답한다`() {
        mockMvc
            .post("/test/body") {
                contentType = MediaType.APPLICATION_JSON
                content = "{"
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("ERR-COMMON-01") }
            }
    }

    @Test
    fun `쿼리 파라미터가 없거나 형식이 틀리거나 제약을 어기면 400과 필드를 담는다`() {
        mockMvc.get("/test/param").andExpect {
            status { isBadRequest() }
            jsonPath("$.error.fields[0].field") { value("size") }
            jsonPath("$.error.fields[0].reason") { value("필수 값입니다.") }
        }
        mockMvc.get("/test/param?size=abc").andExpect {
            status { isBadRequest() }
            jsonPath("$.error.fields[0].field") { value("size") }
        }
        mockMvc.get("/test/param?size=101").andExpect {
            status { isBadRequest() }
            jsonPath("$.error.fields[0].field") { value("size") }
        }
    }

    @Test
    fun `없는 URL이나 지원하지 않는 Method는 ERR-COMMON-04로 응답한다`() {
        mockMvc.get("/test/unknown").andExpect {
            status { isNotFound() }
            jsonPath("$.error.code") { value("ERR-COMMON-04") }
        }
        mockMvc.post("/test/business").andExpect {
            status { isNotFound() }
            jsonPath("$.error.code") { value("ERR-COMMON-04") }
        }
    }

    @Test
    fun `처리하지 못한 예외는 500과 traceId로 응답한다`() {
        mockMvc.get("/test/unexpected").andExpect {
            status { isInternalServerError() }
            jsonPath("$.error.code") { value("ERR-COMMON-05") }
            jsonPath("$.error.message") { value("알 수 없는 오류가 발생했습니다.") }
            jsonPath("$.error.traceId") { isString() }
        }
    }

    @RestController
    class TestController {
        @GetMapping("/test/business")
        fun business(): String = throw BusinessException(ErrorCode.UNAUTHORIZED)

        @PostMapping("/test/body")
        fun body(
            @Valid @RequestBody request: TestRequest,
        ): String = request.name

        @GetMapping("/test/param")
        fun param(
            @RequestParam @Max(100) size: Int,
        ): Int = size

        @GetMapping("/test/unexpected")
        fun unexpected(): String = throw IllegalStateException("테스트용 예외")
    }

    data class TestRequest(
        @field:NotBlank(message = "필수 값입니다.")
        val name: String,
    )
}
