package kr.co.gscode.deployment.approval

import com.sun.net.httpserver.HttpServer
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.approval.service.ApprovalService
import kr.co.gscode.deployment.publish.domain.ReviewDecision
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.core.task.SyncTaskExecutor
import org.springframework.core.task.TaskExecutor
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 공개 심사 결과를 Teams·Outlook으로 보내는지 확인합니다(S15P31A406-275).
 * 워크플로 webhook 대신 로컬 HTTP 서버를 띄우고, 커밋 뒤 발송을 같은 스레드에서 실행해 요청이 끝나면 결과를 바로 확인합니다.
 * 판정을 커밋해야 하므로 테스트 트랜잭션을 쓰지 않고, 끝나면 데이터를 지웁니다.
 */
@IntegrationTest
@Import(ReviewResultWebhookTest.SyncExecutorConfiguration::class)
class ReviewResultWebhookTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val approvalService: ApprovalService,
    @Autowired private val transactionTemplate: TransactionTemplate,
) {
    private var templateId = 0L
    private var requesterId = 0L
    private var ownerId = 0L
    private var reviewerId = 0L

    @BeforeEach
    fun setUp() {
        received.clear()
        responseStatus = 202
        requesterId = insertMember("requester", "DEVELOPER")
        ownerId = insertMember("owner", "DEVELOPER")
        reviewerId = insertMember("reviewer", "REVIEWER")
        templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('webhook', 'test/webhook') RETURNING template_id")
    }

    @AfterEach
    fun cleanUp() {
        listOf("notification", "publish_request", "app", "template", "member").forEach { jdbcTemplate.update("DELETE FROM $it") }
    }

    @Test
    fun `승인·보완 요청이 커밋되면 Teams와 Outlook에 같은 제목·내용·포털 링크를 보낸다`() {
        val expected =
            mapOf(
                "approve" to ("공개 승인" to "공개 심사가 승인되어 사내에 공개되었습니다.\n심사 의견: 의견 approve"),
                "request-changes" to
                    ("보완 요청" to "공개 심사에서 보완을 요청받았습니다. 고친 뒤 다시 공개 요청해 주세요.\n심사 의견: 의견 request-changes"),
            )
        expected.forEach { (action, result) ->
            received.clear()
            val appId = insertApp("앱 $action", "app-$action")
            val requestId = insertPublishRequest(appId)

            decide(action, requestId, """{"reason": "의견 $action"}""")

            val (label, content) = result
            val title = "「앱 $action」 $label"
            val link = "$PORTAL_URL/apps/$appId"
            assertEquals(listOf(TEAMS_PATH, OUTLOOK_PATH), received.map { it.path }, action)

            val card =
                received
                    .first { it.path == TEAMS_PATH }
                    .body
                    .path("attachments")[0]
                    .path("content")
            val texts =
                card
                    .path("body")
                    .iterator()
                    .asSequence()
                    .map { it.path("text").asString() }
                    .toList()
            assertEquals(listOf("GSCode", title, content, "받는 사람: requester, owner"), texts, action)
            assertEquals("포털에서 열기", card.path("actions")[0].path("title").asString())
            assertEquals(link, card.path("actions")[0].path("url").asString())

            val mail = received.first { it.path == OUTLOOK_PATH }.body
            assertEquals("requester@example.com;owner@example.com", mail.path("to").asString(), action)
            assertEquals(title, mail.path("subject").asString(), action)
            assertTrue(mail.path("body").asString().contains("<a href=\"$link\" style="), action)
            assertTrue(mail.path("body").asString().contains(">포털에서 열기</a>"), action)
        }
    }

    @Test
    fun `판정이 롤백되면 플랫폼 알림도 외부 발송도 없다`() {
        ReviewDecision.entries.forEach { decision ->
            val appId = insertApp("롤백 앱 ${decision.name}", "rollback-${decision.name.lowercase().replace('_', '-')}")
            val requestId = insertPublishRequest(appId)

            transactionTemplate.executeWithoutResult { status ->
                approvalService.decide(reviewerId, requestId, decision, "의견")
                status.setRollbackOnly()
            }

            assertEquals(
                "PENDING",
                jdbcTemplate.queryForObject(
                    "SELECT status::text FROM publish_request WHERE publish_request_id = ?",
                    String::class.java,
                    requestId,
                ),
            )
        }
        assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM notification", Long::class.java))
        assertTrue(received.isEmpty())
    }

    @Test
    fun `webhook이 실패해도 판정과 플랫폼 알림은 그대로 남는다`() {
        responseStatus = 500
        val appId = insertApp("실패 앱", "webhook-failure")
        val requestId = insertPublishRequest(appId)

        decide("request-changes", requestId, """{"reason": "사용 데이터 범위를 줄여 주세요."}""")

        // 채널마다 처음 한 번과 재시도 한 번(max-retries=1)
        assertEquals(listOf(TEAMS_PATH, TEAMS_PATH, OUTLOOK_PATH, OUTLOOK_PATH), received.map { it.path })
        assertEquals(
            "CHANGE_REQUIRED",
            jdbcTemplate.queryForObject(
                "SELECT status::text FROM publish_request WHERE publish_request_id = ?",
                String::class.java,
                requestId,
            ),
        )
        assertEquals(2, jdbcTemplate.queryForObject("SELECT count(*) FROM notification", Long::class.java))
    }

    private fun decide(
        action: String,
        publishRequestId: Long,
        body: String,
    ) {
        mockMvc
            .post("/api/v1/approvals/$publishRequestId/$action") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(reviewerId))
                contentType = MediaType.APPLICATION_JSON
                content = body
            }.andExpect { status { isOk() } }
    }

    private fun insertApp(
        name: String,
        domain: String,
    ): Long =
        queryForId(
            """
            INSERT INTO app (name, type, category, owner_id, template_id, domain)
            VALUES ('$name', 'FE_ONLY', 'DASHBOARD', $ownerId, $templateId, '$domain') RETURNING app_id
            """.trimIndent(),
        )

    private fun insertPublishRequest(appId: Long): Long =
        queryForId(
            """
            INSERT INTO publish_request (app_id, requester_id, image_name, change_log)
            VALUES ($appId, $requesterId, 'gscode/webhook:1.0.0', '첫 공개 배포') RETURNING publish_request_id
            """.trimIndent(),
        )

    private fun insertMember(
        name: String,
        role: String,
    ): Long =
        queryForId(
            """
            INSERT INTO member (name, sso_subject, email, role)
            VALUES ('$name', 'sso-$name', '$name@example.com', '$role') RETURNING member_id
            """.trimIndent(),
        )

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))

    @TestConfiguration(proxyBeanMethods = false)
    class SyncExecutorConfiguration {
        /** 커밋 뒤 외부 발송을 같은 스레드에서 실행해, 요청이 끝나면 결과를 바로 확인할 수 있게 합니다. */
        @Bean(TaskExecutionAutoConfiguration.APPLICATION_TASK_EXECUTOR_BEAN_NAME)
        fun applicationTaskExecutor(): TaskExecutor = SyncTaskExecutor()
    }

    private data class Received(
        val path: String,
        val body: JsonNode,
    )

    companion object {
        private const val PORTAL_URL = "https://portal.test.gscode"
        private const val TEAMS_PATH = "/teams"
        private const val OUTLOOK_PATH = "/outlook"

        private val jsonMapper = JsonMapper.builder().build()
        private val received = CopyOnWriteArrayList<Received>()

        @Volatile
        private var responseStatus = 202

        private val server: HttpServer =
            HttpServer.create(InetSocketAddress("localhost", 0), 0).apply {
                createContext("/") { exchange ->
                    received += Received(exchange.requestURI.path, jsonMapper.readTree(exchange.requestBody.readAllBytes()))
                    exchange.sendResponseHeaders(responseStatus, -1)
                    exchange.close()
                }
                start()
            }

        @JvmStatic
        @DynamicPropertySource
        fun webhookProperties(registry: DynamicPropertyRegistry) {
            val base = "http://localhost:${server.address.port}"
            registry.add("gscode.notification.teams.webhook-url") { "$base$TEAMS_PATH?api-version=1&sig=test" }
            registry.add("gscode.notification.outlook.webhook-url") { "$base$OUTLOOK_PATH?api-version=1&sig=test" }
            registry.add("gscode.mcp.portal-url") { PORTAL_URL }
            registry.add("gscode.notification.retry.max-retries") { 1 }
            registry.add("gscode.notification.retry.delay") { "1ms" }
        }

        @JvmStatic
        @AfterAll
        fun stopServer() = server.stop(0)
    }
}
