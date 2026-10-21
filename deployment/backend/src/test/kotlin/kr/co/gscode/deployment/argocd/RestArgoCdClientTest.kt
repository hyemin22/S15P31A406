package kr.co.gscode.deployment.argocd

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withException
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

class RestArgoCdClientTest {
    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val client = RestArgoCdClient(ArgoCdProperties(BASE_URL, TOKEN), builder)

    @Test
    fun `Application의 동기화 상태와 리비전, 헬스 상태를 읽는다`() {
        server
            .expect(requestTo("$BASE_URL/api/v1/applications/oil-stock-3-routing"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("Authorization", "Bearer $TOKEN"))
            .andRespond(
                withSuccess(
                    """{"metadata": {"name": "oil-stock-3-routing"},
                        "status": {"sync": {"status": "Synced", "revision": "abc123"}, "health": {"status": "Healthy"}, "resources": []}}""",
                    MediaType.APPLICATION_JSON,
                ),
            )

        assertEquals(ArgoApplication("Synced", "abc123", "Healthy"), client.findApplication("oil-stock-3-routing"))
        server.verify()
    }

    @Test
    fun `없거나 읽을 권한이 없는 Application은 null이다`() {
        server.expect(requestTo("$BASE_URL/api/v1/applications/missing")).andRespond(withStatus(HttpStatus.NOT_FOUND))
        server.expect(requestTo("$BASE_URL/api/v1/applications/hidden")).andRespond(withStatus(HttpStatus.FORBIDDEN))

        assertNull(client.findApplication("missing"))
        assertNull(client.findApplication("hidden"))
    }

    @Test
    fun `Argo CD 오류나 네트워크 오류, 설정이 없으면 ERR-COMMON-07이다`() {
        server.expect(requestTo("$BASE_URL/api/v1/applications/a")).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR))
        server.expect(requestTo("$BASE_URL/api/v1/applications/a")).andRespond(withException(IOException("연결 실패")))
        repeat(2) {
            val error = assertFailsWith<BusinessException> { client.findApplication("a") }
            assertEquals(ErrorCode.EXTERNAL_SYSTEM_ERROR, error.errorCode)
        }

        val disabled = RestArgoCdClient(ArgoCdProperties(), RestClient.builder())
        assertFalse(disabled.isEnabled)
        assertFailsWith<BusinessException> { disabled.findApplication("a") }
    }

    @Test
    fun `새로 고침은 실패해도 예외를 던지지 않는다`() {
        server.expect(requestTo("$BASE_URL/api/v1/applications/a?refresh=normal")).andRespond(withStatus(HttpStatus.FORBIDDEN))
        server.expect(requestTo("$BASE_URL/api/v1/applications/a?refresh=normal")).andRespond(withException(IOException("연결 실패")))

        repeat(2) { client.refresh("a") }
        server.verify()
    }

    private companion object {
        const val BASE_URL = "http://argocd.example.com"
        const val TOKEN = "argocd-token"
    }
}
