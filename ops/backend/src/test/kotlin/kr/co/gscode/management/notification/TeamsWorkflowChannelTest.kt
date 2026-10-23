package kr.co.gscode.management.notification

import com.sun.net.httpserver.HttpServer
import kr.co.gscode.management.notification.channel.ExternalMessage
import kr.co.gscode.management.notification.channel.NotificationProperties
import kr.co.gscode.management.notification.channel.TeamsWorkflowChannel
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.web.client.RestClientResponseException
import java.net.InetSocketAddress
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// 워크플로 webhook 대신 로컬 HTTP 서버를 띄워, 실제로 보내는 요청 본문과 실패 처리를 확인합니다.
class TeamsWorkflowChannelTest {
    private lateinit var server: HttpServer
    private var responseStatus = 202
    private var receivedBody = ""
    private var receivedQuery: String? = null

    @BeforeEach
    fun startServer() {
        server = HttpServer.create(InetSocketAddress("localhost", 0), 0)
        server.createContext("/workflows") { exchange ->
            receivedQuery = exchange.requestURI.rawQuery
            receivedBody = exchange.requestBody.readAllBytes().toString(Charsets.UTF_8)
            exchange.sendResponseHeaders(responseStatus, -1)
            exchange.close()
        }
        server.start()
    }

    @AfterEach
    fun stopServer() = server.stop(0)

    @Test
    fun `Adaptive Card로 제목·내용·받는 사람과 운영 관리 링크를 보낸다`() {
        channel().send(ExternalMessage("[장애] 매출 대시보드 (PROD)", "헬스체크 3회 연속 실패", "/services/12", listOf("홍길동", "관리자"), emptyList()))

        assertTrue(receivedBody.contains("\"contentType\":\"application/vnd.microsoft.card.adaptive\""))
        assertTrue(receivedBody.contains("\"type\":\"AdaptiveCard\""))
        assertTrue(receivedBody.contains("[장애] 매출 대시보드 (PROD)"))
        assertTrue(receivedBody.contains("받는 사람: 홍길동, 관리자"))
        assertTrue(receivedBody.contains("\"url\":\"http://ops.example.com/services/12\""))
    }

    @Test
    fun `webhook URL의 인코딩된 쿼리를 다시 인코딩하지 않는다`() {
        channel().send(ExternalMessage("제목", "내용", null, emptyList(), emptyList()))

        assertEquals(SIGNED_QUERY, receivedQuery)
    }

    @Test
    fun `링크가 없으면 열기 버튼을 달지 않는다`() {
        channel().send(ExternalMessage("제목", "내용", null, emptyList(), emptyList()))

        assertFalse(receivedBody.contains("Action.OpenUrl"))
    }

    @Test
    fun `webhook이 오류로 응답하면 예외를 던진다`() {
        responseStatus = 400

        assertFailsWith<RestClientResponseException> { channel().send(ExternalMessage("제목", "내용", null, emptyList(), emptyList())) }
    }

    @Test
    fun `webhook URL이 비어 있으면 꺼진 채널이다`() {
        assertFalse(TeamsWorkflowChannel(NotificationProperties()).enabled)
    }

    private fun channel(): TeamsWorkflowChannel {
        val url = "http://localhost:${server.address.port}/workflows?$SIGNED_QUERY"
        return TeamsWorkflowChannel(
            NotificationProperties(teams = NotificationProperties.Teams(url), webBaseUrl = "http://ops.example.com/"),
        )
    }

    private companion object {
        /** 워크플로 webhook URL처럼 `/`가 `%2F`로 인코딩된 쿼리입니다. */
        const val SIGNED_QUERY = "api-version=1&sp=%2Ftriggers%2Fmanual%2Frun&sig=abc"
    }
}
