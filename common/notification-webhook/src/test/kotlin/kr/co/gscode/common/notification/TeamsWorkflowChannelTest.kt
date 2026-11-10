package kr.co.gscode.common.notification

import com.sun.net.httpserver.HttpServer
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
    fun `Adaptive Card로 제목·내용·받는 사람과 링크를 보낸다`() {
        channel().send(ExternalMessage("[장애] 매출 대시보드 (PROD)", "헬스체크 3회 연속 실패", "/services/12", listOf("홍길동", "관리자"), emptyList()))

        assertTrue(receivedBody.contains("\"contentType\":\"application/vnd.microsoft.card.adaptive\""))
        assertTrue(receivedBody.contains("\"type\":\"AdaptiveCard\""))
        // 제목의 대괄호는 마크다운 링크가 되지 않게 이스케이프한다(JSON 안에서는 백슬래시가 두 번 적힌다)
        assertTrue(receivedBody.contains("\\\\[장애\\\\] 매출 대시보드 (PROD)"))
        assertTrue(receivedBody.contains("받는 사람: 홍길동, 관리자"))
        assertTrue(receivedBody.contains("\"url\":\"http://ops.example.com/services/12\""))
        assertTrue(receivedBody.contains("\"title\":\"자세히 보기\""))
        // 첫 줄은 GSCode(화면 이름은 적지 않음), 장애는 빨간 제목
        assertTrue(receivedBody.contains("\"text\":\"GSCode\""))
        assertFalse(receivedBody.contains("운영 관리"))
        assertTrue(receivedBody.contains("\"color\":\"Attention\""))
    }

    @Test
    fun `사용자가 정한 값의 마크다운 링크는 이스케이프해서 링크로 그려지지 않는다`() {
        val card =
            channel().card(
                ExternalMessage(
                    "「[긴급: 재로그인](https://e.example)」 공개 요청",
                    "변경 내용: [승인 화면 열기](https://e.example/login)",
                    "/apps/3",
                    listOf("[홍길동](https://e.example)"),
                    emptyList(),
                ),
            )

        val texts = texts(card)
        assertEquals("「\\[긴급: 재로그인\\](https://e.example)」 공개 요청", texts[1])
        assertEquals("변경 내용: \\[승인 화면 열기\\](https://e.example/login)", texts[2])
        assertEquals("받는 사람: \\[홍길동\\](https://e.example)", texts[3])
        // 링크는 설정 주소로 만든 열기 버튼 하나뿐이다
        assertEquals("http://ops.example.com/apps/3", action(card)["url"])
    }

    @Test
    fun `값에 든 백슬래시도 이스케이프해서 대괄호 이스케이프를 무력화하지 못한다`() {
        val card = channel().card(ExternalMessage("제목", "\\[x](https://e.example)", null, emptyList(), emptyList()))

        assertEquals("\\\\\\[x\\](https://e.example)", texts(card)[2])
    }

    @Test
    fun `제목 색은 이스케이프 전 제목의 종류로 정한다`() {
        val card = channel().card(ExternalMessage("[장애] 앱", "내용", null, emptyList(), emptyList()))

        assertEquals("Attention", blocks(card)[1]["color"])
    }

    @Test
    fun `알림에 링크 글자가 있으면 버튼에 그 글자를 쓰고, 복구는 초록 제목이다`() {
        channel().send(ExternalMessage("[복구] 매출 대시보드 (PROD)", "내용", "/services/12", emptyList(), emptyList(), "포털에서 열기"))

        assertTrue(receivedBody.contains("\"title\":\"포털에서 열기\""))
        assertTrue(receivedBody.contains("\"color\":\"Good\""))
        assertFalse(receivedBody.contains("받는 사람"))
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
        assertFalse(TeamsWorkflowChannel(NotificationWebhookProperties()).enabled)
    }

    @Suppress("UNCHECKED_CAST")
    private fun content(card: Map<String, Any?>): Map<String, Any?> =
        (card["attachments"] as List<Map<String, Any?>>).single()["content"] as Map<String, Any?>

    @Suppress("UNCHECKED_CAST")
    private fun blocks(card: Map<String, Any?>): List<Map<String, Any?>> = content(card)["body"] as List<Map<String, Any?>>

    private fun texts(card: Map<String, Any?>): List<Any?> = blocks(card).map { it["text"] }

    @Suppress("UNCHECKED_CAST")
    private fun action(card: Map<String, Any?>): Map<String, Any?> = (content(card)["actions"] as List<Map<String, Any?>>).single()

    private fun channel(): TeamsWorkflowChannel {
        val url = "http://localhost:${server.address.port}/workflows?$SIGNED_QUERY"
        return TeamsWorkflowChannel(
            NotificationWebhookProperties(
                teams = NotificationWebhookProperties.Teams(url),
                webBaseUrl = "http://ops.example.com/",
                linkLabel = "자세히 보기",
            ),
        )
    }

    private companion object {
        /** 워크플로 webhook URL처럼 `/`가 `%2F`로 인코딩된 쿼리입니다. */
        const val SIGNED_QUERY = "api-version=1&sp=%2Ftriggers%2Fmanual%2Frun&sig=abc"
    }
}
