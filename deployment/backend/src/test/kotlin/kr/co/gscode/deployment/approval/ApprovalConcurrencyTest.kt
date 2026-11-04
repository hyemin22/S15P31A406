package kr.co.gscode.deployment.approval

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.securityscan.SecurityScanTestData
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import tools.jackson.databind.json.JsonMapper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 여러 승인자가 같은 요청을 동시에 처리해도 판정이 하나만 남는지 확인합니다.
 * 요청마다 트랜잭션을 커밋해야 하므로 테스트 트랜잭션을 쓰지 않고, 끝나면 데이터를 지웁니다.
 */
@IntegrationTest
class ApprovalConcurrencyTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val jsonMapper: JsonMapper,
) {
    private var requesterId = 0L
    private var publishRequestId = 0L

    @BeforeEach
    fun setUp() {
        requesterId = insertMember("requester", "DEVELOPER")
        val templateId =
            queryForId("INSERT INTO template (name, repo_url) VALUES ('concurrency', 'test/concurrency') RETURNING template_id")
        val appId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain)
                VALUES ('동시 승인 앱', 'FE_ONLY', 'ETC', $requesterId, $templateId, 'concurrent-approval') RETURNING app_id
                """.trimIndent(),
            )
        publishRequestId =
            queryForId(
                """
                INSERT INTO publish_request (app_id, requester_id, image_name, change_log, trivy_result)
                VALUES ($appId, $requesterId, 'gscode/concurrent-approval:1.0.0', '첫 공개 배포', '${SecurityScanTestData.PASS_JSON}')
                RETURNING publish_request_id
                """.trimIndent(),
            )
    }

    @AfterEach
    fun cleanUp() {
        listOf("notification", "publish_request", "app", "template", "member").forEach { jdbcTemplate.update("DELETE FROM $it") }
    }

    @Test
    fun `두 승인자가 동시에 승인과 보완 요청을 하면 하나만 성공한다`() {
        val first = insertMember("first-reviewer", "REVIEWER")
        val second = insertMember("second-reviewer", "REVIEWER")

        val results = sendConcurrently(first to approval("approve"), second to approval("request-changes"))

        // 승인은 202(반영 중)로 답하고, 반영은 응답 전에 끝납니다(InlineApprovalPublishConfiguration).
        assertTrue(results.map { it.first } in listOf(listOf(202, 409), listOf(409, 200)))
        assertEquals("ERR-APR-01", results.single { it.first == 409 }.second)
        val status =
            jdbcTemplate.queryForObject(
                "SELECT status::text FROM publish_request WHERE publish_request_id = ?",
                String::class.java,
                publishRequestId,
            )
        assertEquals(if (results.first().first == 202) "APPROVED" else "CHANGE_REQUIRED", status)
    }

    @Test
    fun `요청자의 취소와 승인자의 승인이 동시에 들어오면 하나만 반영된다`() {
        val reviewer = insertMember("reviewer", "REVIEWER")

        val results = sendConcurrently(requesterId to "/api/v1/publish-requests/$publishRequestId/cancel", reviewer to approval("approve"))

        val (cancel, approve) = results
        assertTrue(listOf(cancel.first, approve.first) in listOf(listOf(200, 409), listOf(409, 202)))
        val status =
            jdbcTemplate.queryForObject(
                "SELECT status::text FROM publish_request WHERE publish_request_id = ?",
                String::class.java,
                publishRequestId,
            )
        if (cancel.first == 200) {
            assertEquals("ERR-APR-01" to "CANCELED", approve.second to status)
        } else {
            assertEquals("ERR-DEP-05" to "APPROVED", cancel.second to status)
        }
    }

    private fun approval(action: String) = "/api/v1/approvals/$publishRequestId/$action"

    /** 요청을 동시에 보내고 (상태 코드, 오류 코드) 목록을 보낸 순서대로 돌려줍니다. */
    private fun sendConcurrently(vararg requests: Pair<Long, String>): List<Pair<Int, String?>> {
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(requests.size)
        try {
            val futures =
                requests.map { (memberId, path) ->
                    executor.submit<Pair<Int, String?>> {
                        start.await()
                        val response =
                            mockMvc
                                .post(path) {
                                    header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId))
                                    contentType = MediaType.APPLICATION_JSON
                                    content = """{"reason": "동시 처리"}"""
                                }.andReturn()
                                .response
                        val code = jsonMapper.readTree(response.contentAsString).path("error").path("code")
                        val errorCode = code.takeUnless { it.isMissingNode }?.asString()
                        response.status to errorCode
                    }
                }
            start.countDown()
            return futures.map { it.get() }
        } finally {
            executor.shutdown()
        }
    }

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
}
