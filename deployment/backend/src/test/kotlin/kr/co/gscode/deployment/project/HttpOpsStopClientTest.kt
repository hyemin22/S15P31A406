package kr.co.gscode.deployment.project

import kr.co.gscode.deployment.applog.OpsApiProperties
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.project.service.HttpOpsStopClient
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.content
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withException
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.web.client.RestClient
import java.io.IOException
import java.time.OffsetDateTime
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class HttpOpsStopClientTest {
    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val client = HttpOpsStopClient(OpsApiProperties(BASE_URL, TOKEN), builder)

    @Test
    fun `운영 관리 내부 API를 내부 호출 토큰으로 불러 담당자를 수행자로 중지를 시작한다`() {
        server
            .expect(requestTo("$BASE_URL/internal/v1/apps/7/stop"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("Authorization", "Bearer $TOKEN"))
            .andExpect(content().json("""{"actorId":3,"reason":"업무 종료"}"""))
            .andRespond(
                withStatus(HttpStatus.ACCEPTED).contentType(MediaType.APPLICATION_JSON).body(
                    """{"data":{"projectId":7,"operation":"STOP","eventId":41,"startedAt":"2026-11-03T10:00:00+09:00","status":"IN_PROGRESS"}}""",
                ),
            )

        val started = client.stop(7, 3, "업무 종료")

        assertEquals(41, started.eventId)
        assertEquals(OffsetDateTime.parse("2026-11-03T10:00:00+09:00").toInstant(), started.startedAt.toInstant())
        server.verify()
    }

    @Test
    fun `없는 앱은 ERR-PROJ-01, 작업 중이거나 운영 중이 아니면 ERR-SVC-01, 설정이 없거나 그 밖의 실패는 ERR-COMMON-07이다`() {
        listOf(HttpStatus.NOT_FOUND, HttpStatus.CONFLICT, HttpStatus.UNAUTHORIZED).forEach {
            server.expect(requestTo("$BASE_URL/internal/v1/apps/7/stop")).andRespond(withStatus(it))
        }
        server.expect(requestTo("$BASE_URL/internal/v1/apps/7/stop")).andRespond(withException(IOException("연결 실패")))

        assertEquals(ErrorCode.PROJECT_NOT_FOUND, stopError(client))
        assertEquals(ErrorCode.APP_IN_CLEANUP, stopError(client))
        assertEquals(ErrorCode.EXTERNAL_SYSTEM_ERROR, stopError(client))
        assertEquals(ErrorCode.EXTERNAL_SYSTEM_ERROR, stopError(client))
        assertEquals(ErrorCode.EXTERNAL_SYSTEM_ERROR, stopError(HttpOpsStopClient(OpsApiProperties(BASE_URL, ""), RestClient.builder())))
        server.verify()
    }

    private fun stopError(client: HttpOpsStopClient): ErrorCode = assertFailsWith<BusinessException> { client.stop(7, 3, "사유") }.errorCode

    private companion object {
        const val BASE_URL = "http://ops.example.invalid"
        const val TOKEN = "internal-jwt"
    }
}
