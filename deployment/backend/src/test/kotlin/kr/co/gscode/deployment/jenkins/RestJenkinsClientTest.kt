package kr.co.gscode.deployment.jenkins

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.mock.http.client.MockClientHttpRequest
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.content
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withException
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.web.client.RestClient
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class RestJenkinsClientTest {
    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val client = RestJenkinsClient(JenkinsProperties(BASE_URL, USERNAME, API_TOKEN, JOB), builder)
    private val request = PipelineTriggerRequest(3, "https://gitlab.example.com/gscode-apps/oil-stock.git", "main")

    @Test
    fun `API 토큰으로 인증해 파라미터와 함께 파이프라인을 실행하고 대기열 번호를 돌려준다`() {
        var sentRequestId: String? = null
        server
            .expect(requestTo("$BASE_URL/job/$JOB/buildWithParameters"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header(HttpHeaders.AUTHORIZATION, BASIC_AUTH))
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED))
            .andExpect(
                content().formDataContains(
                    mapOf(
                        "PROJECT_ID" to "3",
                        "REPO_URL" to "https://gitlab.example.com/gscode-apps/oil-stock.git",
                        "GIT_REF" to "main",
                    ),
                ),
            ).andExpect { sentRequestId = formValue(it as MockClientHttpRequest, "REQUEST_ID") }
            .andRespond(withStatus(HttpStatus.CREATED).location(URI.create("$BASE_URL/queue/item/42/")))

        val queued = client.triggerPipeline(request)

        assertEquals(QueuedPipeline(checkNotNull(sentRequestId), 42), queued)
        server.verify()
    }

    @Test
    fun `대기열 주소가 없어도 실행 ID는 돌려준다`() {
        server.expect(requestTo("$BASE_URL/job/$JOB/buildWithParameters")).andRespond(withStatus(HttpStatus.CREATED))

        assertNull(client.triggerPipeline(request).queueItemId)
    }

    @Test
    fun `Jenkins 오류나 네트워크 오류는 ERR-COMMON-07이다`() {
        server.expect(requestTo("$BASE_URL/job/$JOB/buildWithParameters")).andRespond(withStatus(HttpStatus.NOT_FOUND))
        server.expect(requestTo("$BASE_URL/job/$JOB/buildWithParameters")).andRespond(withStatus(HttpStatus.UNAUTHORIZED))
        server.expect(requestTo("$BASE_URL/job/$JOB/buildWithParameters")).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR))
        server.expect(requestTo("$BASE_URL/job/$JOB/buildWithParameters")).andRespond(withException(IOException("연결 실패")))

        repeat(4) { assertErrorCode(ErrorCode.EXTERNAL_SYSTEM_ERROR) { client.triggerPipeline(request) } }
    }

    @Test
    fun `설정이 없으면 호출하지 않고 ERR-COMMON-07이다`() {
        val unconfigured = RestJenkinsClient(JenkinsProperties())

        assertErrorCode(ErrorCode.EXTERNAL_SYSTEM_ERROR) { unconfigured.triggerPipeline(request) }
    }

    private fun formValue(
        request: MockClientHttpRequest,
        name: String,
    ): String? =
        request.bodyAsString
            .split('&')
            .map { it.split('=', limit = 2) }
            .firstOrNull { it[0] == name }
            ?.let { URLDecoder.decode(it.getOrElse(1) { "" }, Charsets.UTF_8) }

    private fun assertErrorCode(
        expected: ErrorCode,
        block: () -> Unit,
    ) {
        assertEquals(expected, assertFailsWith<BusinessException> { block() }.errorCode)
    }

    private companion object {
        const val BASE_URL = "https://jenkins.example.com"
        const val USERNAME = "gscode-platform"
        const val API_TOKEN = "test-api-token"
        const val JOB = "gscode-pipeline"
        val BASIC_AUTH = "Basic " + Base64.getEncoder().encodeToString("$USERNAME:$API_TOKEN".toByteArray())
    }
}
