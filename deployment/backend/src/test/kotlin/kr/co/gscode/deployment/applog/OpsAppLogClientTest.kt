package kr.co.gscode.deployment.applog

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.manifest.RouteEnv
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
import java.time.OffsetDateTime
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class OpsAppLogClientTest {
    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val client = OpsAppLogClient(OpsApiProperties(BASE_URL, TOKEN), builder)

    @Test
    fun `운영 관리 내부 API를 내부 호출 토큰으로 불러 로그를 읽는다`() {
        server
            .expect(requestTo("$BASE_URL/internal/v1/apps/7/logs?env=DEV&range=1h&level=WARN&limit=50"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("Authorization", "Bearer $TOKEN"))
            .andRespond(
                withSuccess(
                    """{"data":{"env":"DEV","range":"1h","level":"WARN","imageName":"app@sha256:abc",
                        "from":"2026-10-28T09:00:00+09:00","to":"2026-10-28T10:00:00+09:00",
                        "counts":{"ERROR":2,"WARN":1,"INFO":9,"DEBUG":0,"TRACE":0},
                        "lines":[{"at":"2026-10-28T09:59:00+09:00","level":"ERROR","source":"BE","logger":null,
                          "message":"boom","stackTrace":"java.lang.IllegalStateException: boom"}],
                        "truncated":false}}""",
                    MediaType.APPLICATION_JSON,
                ),
            )

        val logs = client.fetch(7, RouteEnv.DEV, AppLogRange.HOUR, AppLogLevelFilter.WARN, 50)

        assertEquals("app@sha256:abc", logs.imageName)
        assertEquals(2, logs.counts[AppLogLevel.ERROR])
        assertEquals(
            OffsetDateTime.parse("2026-10-28T09:59:00+09:00").toInstant(),
            logs.lines
                .single()
                .at
                .toInstant(),
        )
        assertNull(logs.lines.single().logger)
        assertEquals("boom", logs.lines.single().message)
        server.verify()
    }

    @Test
    fun `운영 관리에 Loki가 없거나 설정이 없으면 ERR-LOG-03, 그 밖의 실패는 ERR-COMMON-07이다`() {
        server.expect(requestTo("$BASE_URL/internal/v1/apps/7/logs?env=PROD&range=24h&level=ERROR&limit=100")).andRespond(
            withStatus(HttpStatus.SERVICE_UNAVAILABLE),
        )
        server.expect(requestTo("$BASE_URL/internal/v1/apps/7/logs?env=PROD&range=24h&level=ERROR&limit=100")).andRespond(
            withStatus(HttpStatus.UNAUTHORIZED),
        )
        server.expect(requestTo("$BASE_URL/internal/v1/apps/7/logs?env=PROD&range=24h&level=ERROR&limit=100")).andRespond(
            withException(IOException("연결 실패")),
        )

        assertEquals(ErrorCode.LOG_STORE_NOT_READY, fetchError(client))
        assertEquals(ErrorCode.EXTERNAL_SYSTEM_ERROR, fetchError(client))
        assertEquals(ErrorCode.EXTERNAL_SYSTEM_ERROR, fetchError(client))
        assertEquals(ErrorCode.LOG_STORE_NOT_READY, fetchError(OpsAppLogClient(OpsApiProperties(BASE_URL, ""), RestClient.builder())))
        assertEquals(ErrorCode.LOG_STORE_NOT_READY, fetchError(OpsAppLogClient(OpsApiProperties("", TOKEN), RestClient.builder())))
        server.verify()
    }

    private fun fetchError(client: OpsAppLogClient): ErrorCode =
        assertFailsWith<BusinessException> { client.fetch(7, RouteEnv.PROD, AppLogRange.DAY, AppLogLevelFilter.ERROR, 100) }.errorCode

    private companion object {
        const val BASE_URL = "http://ops.example.invalid"
        const val TOKEN = "internal-jwt"
    }
}
