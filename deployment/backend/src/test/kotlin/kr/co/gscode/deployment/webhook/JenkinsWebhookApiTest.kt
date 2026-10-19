package kr.co.gscode.deployment.webhook

import kr.co.gscode.deployment.IntegrationTest
import org.hamcrest.Matchers.containsInAnyOrder
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MockMvcResultMatchersDsl
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

/** HOOK-01 통합 테스트입니다. 플랫폼 JWT 없이 시크릿 토큰 헤더로 인증합니다(test 프로필: webhook-token test-webhook-token). */
@IntegrationTest
class JenkinsWebhookApiTest(
    @Autowired private val mockMvc: MockMvc,
) {
    @Test
    fun `토큰이 맞으면 파이프라인 결과를 받고 204로 응답한다`() {
        send(VALID_TOKEN, COMPLETED).andExpect {
            status { isNoContent() }
            content { string("") }
        }
    }

    @Test
    fun `토큰이 없거나 다르면 ERR-HOOK-01이다`() {
        send(null, COMPLETED).andExpect { error(401, "ERR-HOOK-01") }
        send("wrong-token", COMPLETED).andExpect { error(401, "ERR-HOOK-01") }
    }

    @Test
    fun `인증하지 않은 요청에는 본문 검증 결과를 알려 주지 않는다`() {
        send("wrong-token", "{}").andExpect { error(401, "ERR-HOOK-01") }
    }

    @Test
    fun `필수 값이 빠지면 빠진 필드를 알려 준다`() {
        send(VALID_TOKEN, """{"projectId": 3, "result": "SUCCESS"}""").andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[*].field") { value(containsInAnyOrder("requestId", "buildNumber")) }
        }
    }

    @Test
    fun `모르는 빌드 결과는 ERR-COMMON-01이다`() {
        send(VALID_TOKEN, COMPLETED.replace("\"FAILURE\"", "\"BROKEN\"")).andExpect { error(400, "ERR-COMMON-01") }
    }

    @Test
    fun `GET 요청은 웹훅 주소라도 ERR-COMMON-04다`() {
        mockMvc.get("/api/v1/webhooks/jenkins").andExpect { error(404, "ERR-COMMON-04") }
    }

    private fun send(
        token: String?,
        body: String,
    ): ResultActionsDsl =
        mockMvc.post("/api/v1/webhooks/jenkins") {
            token?.let { header(WebhookTokenInterceptor.TOKEN_HEADER, it) }
            contentType = MediaType.APPLICATION_JSON
            content = body
        }

    private fun MockMvcResultMatchersDsl.error(
        httpStatus: Int,
        code: String,
    ) {
        status { isEqualTo(httpStatus) }
        jsonPath("$.error.code") { value(code) }
    }

    private companion object {
        const val VALID_TOKEN = "test-webhook-token"

        /** 파이프라인(gscode-pipeline.Jenkinsfile)이 보내는 본문과 같은 모양입니다. */
        val COMPLETED =
            """
            {
              "requestId": "5f0c2a7e-4b1d-4a8e-9a57-0d7f3c2b9e11", "projectId": 3, "result": "FAILURE",
              "buildNumber": 12, "buildUrl": "https://jenkins.example.com/job/gscode-pipeline/12/", "durationMs": 8123
            }
            """.trimIndent()
    }
}
