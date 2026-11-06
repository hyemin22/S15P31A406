package kr.co.gscode.deployment.approval

import com.sun.net.httpserver.HttpServer
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.approval.service.ApprovalService
import kr.co.gscode.deployment.notification.service.PublishRequestNotifier
import kr.co.gscode.deployment.publish.domain.ReviewDecision
import kr.co.gscode.deployment.publish.repository.PublishRequestRepository
import kr.co.gscode.deployment.securityscan.SecurityScanTestData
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
 * 공개 심사 결과는 메일(Outlook)로, 공개 요청 접수는 관리자 Teams로 보내는지 확인합니다(S15P31A406-275, S15P31A406-444).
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
    @Autowired private val publishRequestNotifier: PublishRequestNotifier,
    @Autowired private val publishRequestRepository: PublishRequestRepository,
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
    fun `승인·보완 요청이 커밋되면 요청자·담당자에게 메일로만 제목·내용·포털 링크를 보낸다`() {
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
            assertEquals(listOf(OUTLOOK_PATH), received.map { it.path }, action)

            val mail = received.single().body
            assertEquals("requester@example.com;owner@example.com", mail.path("to").asString(), action)
            assertEquals(title, mail.path("subject").asString(), action)
            assertTrue(mail.path("body").asString().contains("<a href=\"$link\" style="), action)
            assertTrue(mail.path("body").asString().contains(">포털에서 열기</a>"), action)
            assertTrue(mail.path("body").asString().contains(content.substringBefore("\n")), action)
        }
    }

    @Test
    fun `공개 요청이 들어오면 관리자에게 플랫폼 알림을 남기고 Teams에만 게시하며, 중단된 앱이면 복구 요청으로 알린다`() {
        val adminId = insertMember("admin", "ADMIN")
        val running = insertApp("운영 앱", "running-app")
        val stopped = insertApp("중단 앱", "stopped-app")
        jdbcTemplate.update("UPDATE app SET status = 'STOPPED' WHERE app_id = ?", stopped)

        listOf(running to "「운영 앱」 공개 요청", stopped to "「중단 앱」 복구 요청").forEach { (appId, title) ->
            received.clear()
            val requestId = insertPublishRequest(appId)

            transactionTemplate.executeWithoutResult {
                publishRequestNotifier.notifyRequested(publishRequestRepository.findById(requestId).orElseThrow())
            }

            assertEquals(listOf(TEAMS_PATH), received.map { it.path }, title)
            val texts =
                received
                    .single()
                    .body
                    .path("attachments")[0]
                    .path("content")
                    .path("body")
                    .iterator()
                    .asSequence()
                    .map { it.path("text").asString() }
                    .toList()
            assertEquals(listOf("GSCode", title), texts.take(2), title)
            assertTrue(texts.contains("받는 사람: admin"), title)
            assertEquals(
                listOf(adminId to "/approvals/$requestId"),
                jdbcTemplate.query(
                    "SELECT recipient_id, url FROM notification WHERE title = ?",
                    { rs, _ -> rs.getLong(1) to rs.getString(2) },
                    title,
                ),
            )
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

        // 처음 한 번과 재시도 한 번(max-retries=1). 재시도는 예약한 뒤 다른 스레드에서 보내므로 끝날 때까지 기다립니다(S15P31A406-527).
        val deadline =
            System.nanoTime() +
                java.time.Duration
                    .ofSeconds(5)
                    .toNanos()
        while (received.size < 2 && System.nanoTime() < deadline) Thread.sleep(10)
        Thread.sleep(100)
        assertEquals(listOf(OUTLOOK_PATH, OUTLOOK_PATH), received.map { it.path })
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
            }.andExpect { status { if (action == "approve") isAccepted() else isOk() } }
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
            INSERT INTO publish_request (app_id, requester_id, image_name, change_log, trivy_result)
            VALUES ($appId, $requesterId, 'gscode/webhook:1.0.0', '첫 공개 배포', '${SecurityScanTestData.PASS_JSON}') RETURNING publish_request_id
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
