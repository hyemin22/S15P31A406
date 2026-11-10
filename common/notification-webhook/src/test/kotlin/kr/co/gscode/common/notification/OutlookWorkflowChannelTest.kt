package kr.co.gscode.common.notification

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.web.client.RestClientResponseException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.InetSocketAddress
import kotlin.test.assertContains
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
        val body = sent.path("body").asString()
        assertContains(body, ">GSCode</td>")
        assertContains(body, "font-weight:bold\">[장애] 매출 대시보드 (PROD)</td>")
        assertContains(body, "헬스체크 3회 연속 실패<br>원인: &lt;timeout&gt;")
        // 버튼과, 버튼이 열리지 않을 때 붙여 넣을 주소
        assertContains(body, "<a href=\"http://ops.example.com/services/12\" style=\"display:inline-block")
        assertContains(body, ">자세히 보기</a>")
        assertContains(body, ">http://ops.example.com/services/12</a>")
        assertContains(body, "GSCode에서 자동으로 보낸 알림입니다.")
        assertFalse(body.contains("운영 관리"))
        assertFalse(body.contains("<timeout>"))
    }

    @Test
    fun `사용자가 정한 제목의 태그는 메일 본문에서 링크가 되지 않는다`() {
        channel().send(
            ExternalMessage("「<a href=\"https://e.example\">앱</a>」 공개 요청", "내용", null, listOf("홍길동"), listOf("hong@example.com")),
        )

        val body = received().path("body").asString()
        assertContains(body, "&lt;a href=&quot;https://e.example&quot;&gt;앱&lt;/a&gt;")
        assertFalse(body.contains("<a href=\"https://e.example\""))
    }

    @Test
    fun `링크가 없으면 버튼 없이 내용만 보낸다`() {
        channel().send(ExternalMessage("제목", "내용", null, listOf("홍길동"), listOf("hong@example.com")))

        val body = received().path("body").asString()
        assertContains(body, ">내용</td>")
        assertFalse(body.contains("<a "))
    }

    @Test
    fun `알림에 링크 글자가 있으면 설정 대신 그 글자를 쓴다`() {
        channel().send(
            ExternalMessage("[중단] 매출 대시보드", "내용", "https://portal.example/apps/12", listOf("홍길동"), listOf("hong@example.com"), "포털에서 열기"),
        )

        val body = received().path("body").asString()
        assertContains(body, ">포털에서 열기</a>")
        assertFalse(body.contains("자세히 보기"))
    }

    @Test
    fun `알림 종류에 따라 위쪽 강조선 색을 바꾼다`() {
        val outlook = channel()

        fun accent(title: String) =
            Regex(
                "border-top:4px solid (#[0-9a-f]{6})",
            ).find(outlook.body(ExternalMessage(title, "내용", null, emptyList(), emptyList())))!!.groupValues[1]

        assertEquals("#dd0404", accent("[장애] 매출 대시보드 (PROD)"))
        assertEquals("#dd0404", accent("[비활성 복구 실패] 매출 대시보드"))
        assertEquals("#dd0404", accent("「매출 대시보드」 승인되었으나 마이그레이션 실패로 거부됨"))
        assertEquals("#eaaa08", accent("[삭제 예고] 매출 대시보드"))
        assertEquals("#eaaa08", accent("「매출 대시보드」 보완 요청"))
        assertEquals("#0a8342", accent("[복구] 매출 대시보드 (PROD)"))
        assertEquals("#0a8342", accent("「매출 대시보드」 공개 승인"))
        assertEquals("#12a3ab", accent("[담당 변경] 매출 대시보드"))
        // 관리자에게 온 요청은 끝난 일이 아니므로 「복구」가 들어도 초록이 아닙니다.
        assertEquals("#12a3ab", accent("「매출 대시보드」 공개 요청"))
        assertEquals("#12a3ab", accent("「매출 대시보드」 복구 요청"))
        // 앱 이름에 든 말로는 색이 바뀌지 않습니다.
        assertEquals("#12a3ab", accent("[담당 변경] 장애 신고 앱"))
        assertEquals("#12a3ab", accent("「장애 신고」 공개 대기"))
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
        assertFalse(OutlookWorkflowChannel(NotificationWebhookProperties()).enabled)
    }

    private fun received(): JsonNode = JsonMapper.builder().build().readTree(receivedBody)

    private fun channel(): OutlookWorkflowChannel {
        val url = "http://localhost:${server.address.port}/workflows?api-version=1&sig=abc"
        return OutlookWorkflowChannel(
            NotificationWebhookProperties(
                outlook = NotificationWebhookProperties.Outlook(url),
                webBaseUrl = "http://ops.example.com/",
                linkLabel = "자세히 보기",
            ),
        )
    }
}
