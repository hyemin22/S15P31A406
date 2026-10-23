package kr.co.gscode.management.notification

import com.sun.net.httpserver.HttpServer
import kr.co.gscode.management.notification.channel.ExternalMessage
import kr.co.gscode.management.notification.channel.NotificationProperties
import kr.co.gscode.management.notification.channel.OutlookWorkflowChannel
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.web.client.RestClientResponseException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.InetSocketAddress
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

// 워크플로 webhook 대신 로컬 HTTP 서버를 띄워, 실제로 보내는 요청 본문과 실패 처리를 확인합니다.
class OutlookWorkflowChannelTest {
    private lateinit var server: HttpServer
    private var responseStatus = 202
    private var receivedBody = ""

    @BeforeEach
    fun startServer() {
        server = HttpServer.create(InetSocketAddress("localhost", 0), 0)
        server.createContext("/workflows") { exchange ->
            receivedBody = exchange.requestBody.readAllBytes().toString(Charsets.UTF_8)
            exchange.sendResponseHeaders(responseStatus, -1)
            exchange.close()
        }
        server.start()
    }

    @AfterEach
    fun stopServer() = server.stop(0)

    @Test
    fun `받는 사람을 세미콜론으로 잇고 제목과 HTML 본문을 보낸다`() {
        channel().send(
            ExternalMessage(
                "[장애] 매출 대시보드 (PROD)",
                "헬스체크 3회 연속 실패\n원인: <timeout>",
                "/services/12",
                listOf("홍길동", "관리자"),
                listOf("hong@example.com", "admin@example.com"),
            ),
        )

        val sent = received()
        assertEquals("hong@example.com;admin@example.com", sent.path("to").asString())
        assertEquals("[장애] 매출 대시보드 (PROD)", sent.path("subject").asString())
        assertEquals(
            "<p>헬스체크 3회 연속 실패<br>원인: &lt;timeout&gt;</p>" +
                "<p><a href=\"http://ops.example.com/services/12\">운영 관리에서 열기</a></p>",
            sent.path("body").asString(),
        )
    }

    @Test
    fun `링크가 없으면 내용만 보낸다`() {
        channel().send(ExternalMessage("제목", "내용", null, listOf("홍길동"), listOf("hong@example.com")))

        assertEquals("<p>내용</p>", received().path("body").asString())
    }

    @Test
    fun `webhook이 오류로 응답하면 예외를 던진다`() {
        responseStatus = 400

        assertFailsWith<RestClientResponseException> {
            channel().send(ExternalMessage("제목", "내용", null, listOf("홍길동"), listOf("hong@example.com")))
        }
    }

    @Test
    fun `webhook URL이 비어 있으면 꺼진 채널이다`() {
        assertFalse(OutlookWorkflowChannel(NotificationProperties()).enabled)
    }

    private fun received(): JsonNode = JsonMapper.builder().build().readTree(receivedBody)

    private fun channel(): OutlookWorkflowChannel {
        val url = "http://localhost:${server.address.port}/workflows?api-version=1&sig=abc"
        return OutlookWorkflowChannel(
            NotificationProperties(outlook = NotificationProperties.Outlook(url), webBaseUrl = "http://ops.example.com/"),
        )
    }
}
