package kr.co.gscode.deployment.approval

import jakarta.persistence.EntityManager
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.approval.service.ApprovalPublisher
import kr.co.gscode.deployment.securityscan.SecurityScanTestData
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MockMvcResultMatchersDsl
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.post
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** APR-03·04 배포 승인·보완 요청 통합 테스트입니다. 반려(옛 APR-05)는 없앴습니다(S15P31A406-289). */
@IntegrationTest
@Transactional
class ApprovalApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val entityManager: EntityManager,
    @Autowired private val approvalPublisher: ApprovalPublisher,
) {
    private var requesterId = 0L
    private var developerId = 0L
    private var reviewerId = 0L
    private var adminId = 0L
    private var templateId = 0L
    private var projectId = 0L
    private var publishRequestId = 0L

    @BeforeEach
    fun setUp() {
        requesterId = insertMember("requester", "DEVELOPER")
        developerId = insertMember("developer", "DEVELOPER")
        reviewerId = insertMember("reviewer", "REVIEWER")
        adminId = insertMember("admin", "ADMIN")
        templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('frontend', 'templates/frontend') RETURNING template_id")
        projectId = insertApp(requesterId, "유류 재고 대시보드", "oil-stock")
        publishRequestId = insertPublishRequest(projectId, requesterId)
    }

    @Test
    fun `승인자가 승인하면 APPROVED로 바뀌고 승인자와 처리 일시를 남긴다`() {
        decide("approve", reviewerId).andExpect {
            status { isAccepted() }
            jsonPath("$.data.publishRequestId") { value(publishRequestId) }
            jsonPath("$.data.projectId") { value(projectId) }
            jsonPath("$.data.status") { value("PROMOTING") }
            jsonPath("$.data.reviewer.memberId") { value(reviewerId) }
            jsonPath("$.data.reviewer.name") { value("reviewer") }
            jsonPath("$.data.reviewerComment") { value(null) }
            jsonPath("$.data.closedAt") { isNotEmpty() }
        }

        val saved = savedRequest()
        assertEquals("APPROVED", saved["status"])
        assertEquals(reviewerId, saved["reviewer_id"])
        assertNull(saved["reviewer_comment"])
        assertNotNull(saved["closed_at"])
        assertEquals(mapOf("status" to "OPERATING", "deploy_image_name" to "gscode/oil-stock:1.0.0"), savedApp())
    }

    @Test
    fun `보관된 앱이나 운영 관리가 정리 중인 앱은 승인하지 않고 보완 요청은 할 수 있다`() {
        jdbcTemplate.update("INSERT INTO lifecycle_event (app_id, event_type) VALUES (?, 'STOP_STARTED')", projectId)
        decide("approve", reviewerId).andExpect { error(409, "ERR-SVC-01") }
        assertEquals("PENDING", savedRequest()["status"])

        jdbcTemplate.update("INSERT INTO lifecycle_event (app_id, event_type) VALUES (?, 'STOPPED')", projectId)
        jdbcTemplate.update("UPDATE app SET status = 'ARCHIVED' WHERE app_id = ?", projectId)
        // 앞 요청이 테스트 트랜잭션에 올린 앱 엔티티를 비워, JDBC로 바꾼 상태를 다시 읽게 한다(실제 요청은 요청마다 트랜잭션이 따로임).
        entityManager.clear()
        decide("approve", reviewerId).andExpect { error(409, "ERR-SVC-01") }
        assertEquals(mapOf("status" to "ARCHIVED", "deploy_image_name" to null), savedApp())

        decide("request-changes", reviewerId, """{"reason": "보관된 앱입니다"}""").andExpect { status { isOk() } }
        assertEquals("CHANGE_REQUIRED", savedRequest()["status"])
    }

    @Test
    fun `중지된 앱을 승인하면 새 버전으로 다시 운영하고 사용 기한을 30일로 새로 잡는다`() {
        jdbcTemplate.update("INSERT INTO lifecycle_event (app_id, event_type) VALUES (?, 'STOPPED')", projectId)
        jdbcTemplate.update("UPDATE app SET status = 'STOPPED', expires_at = now() - interval '60 days' WHERE app_id = ?", projectId)
        entityManager.clear()

        decide("approve", reviewerId).andExpect { status { isAccepted() } }

        assertEquals("APPROVED", savedRequest()["status"])
        assertEquals(mapOf("status" to "OPERATING", "deploy_image_name" to "gscode/oil-stock:1.0.0"), savedApp())
        val days =
            jdbcTemplate.queryForObject(
                "SELECT round(extract(epoch FROM expires_at - now()) / 86400)::int FROM app WHERE app_id = ?",
                Int::class.java,
                projectId,
            )
        assertEquals(30, days)
    }

    @Test
    fun `운영 중인 앱의 업데이트를 승인하면 공개 이미지를 새 버전으로 바꾼다`() {
        jdbcTemplate.update(
            "UPDATE app SET status = 'OPERATING', deploy_image_name = 'gscode/oil-stock:0.9.0' WHERE app_id = ?",
            projectId,
        )

        decide("approve", reviewerId).andExpect { status { isAccepted() } }

        assertEquals(mapOf("status" to "OPERATING", "deploy_image_name" to "gscode/oil-stock:1.0.0"), savedApp())
    }

    @Test
    fun `승인할 때 남긴 의견은 앞뒤 공백을 지우고 저장한다`() {
        decide("approve", reviewerId, """{"reason": "  확인했습니다.  "}""").andExpect {
            status { isAccepted() }
            jsonPath("$.data.reviewerComment") { value("확인했습니다.") }
        }
        assertEquals("확인했습니다.", savedRequest()["reviewer_comment"])
    }

    @Test
    fun `관리자도 승인할 수 있다`() {
        decide("approve", adminId).andExpect {
            status { isAccepted() }
            jsonPath("$.data.reviewer.memberId") { value(adminId) }
        }
    }

    @Test
    fun `보완 요청은 사유와 함께 CHANGE_REQUIRED로 끝낸다`() {
        decide("request-changes", reviewerId, """{"reason": "사용 데이터 범위를 줄여 주세요."}""").andExpect {
            status { isOk() }
            jsonPath("$.data.status") { value("CHANGE_REQUIRED") }
            jsonPath("$.data.reviewerComment") { value("사용 데이터 범위를 줄여 주세요.") }
        }
        assertEquals("CHANGE_REQUIRED", savedRequest()["status"])
        assertEquals(mapOf("status" to "DEVELOPING", "deploy_image_name" to null), savedApp())
    }

    @Test
    fun `반려 API는 없어서 ERR-COMMON-04이고 요청을 바꾸지 않는다`() {
        decide("reject", reviewerId, """{"reason": "사내 보안 정책에 맞지 않습니다."}""").andExpect { error(404, "ERR-COMMON-04") }

        assertEquals("PENDING", savedRequest()["status"])
        assertNull(savedRequest()["reviewer_id"])
        assertEquals(emptyList<Saved>(), savedNotifications())
    }

    @Test
    fun `보완 요청에 사유가 없으면 ERR-APR-02이고 상태를 바꾸지 않는다`() {
        decide("request-changes", reviewerId).andExpect { error(400, "ERR-APR-02") }
        decide("request-changes", reviewerId, "{}").andExpect { error(400, "ERR-APR-02") }
        decide("request-changes", reviewerId, """{"reason": "   "}""").andExpect { error(400, "ERR-APR-02") }
        assertEquals("PENDING", savedRequest()["status"])
    }

    @Test
    fun `의견이 2000자를 넘으면 ERR-COMMON-01이다`() {
        decide("request-changes", reviewerId, """{"reason": "${"가".repeat(2001)}"}""").andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[0].field") { value("reason") }
        }
    }

    @Test
    fun `승인 권한이 없는 현업자는 처리할 수 없다`() {
        listOf("approve", "request-changes").forEach { action ->
            decide(action, developerId, """{"reason": "사유"}""").andExpect { error(403, "ERR-COMMON-03") }
        }
        assertEquals("PENDING", savedRequest()["status"])
    }

    @Test
    fun `승인자도 자기 요청은 처리할 수 없다`() {
        val ownAppId = insertApp(reviewerId, "승인자의 앱", "reviewer-app")
        val ownRequestId = insertPublishRequest(ownAppId, reviewerId)

        decide("approve", reviewerId, publishRequestId = ownRequestId).andExpect { error(403, "ERR-COMMON-03") }
        decide("approve", adminId, publishRequestId = ownRequestId).andExpect { status { isAccepted() } }
    }

    @Test
    fun `심사 중 담당자가 승인자로 바뀌면 새 담당자는 요청자가 아니어도 처리할 수 없다`() {
        jdbcTemplate.update("UPDATE app SET owner_id = ? WHERE app_id = ?", reviewerId, projectId)

        decide("approve", reviewerId).andExpect { error(403, "ERR-COMMON-03") }
        decide("request-changes", reviewerId, """{"reason": "보완해 주세요."}""").andExpect { error(403, "ERR-COMMON-03") }
        assertEquals("PENDING", savedRequest()["status"])

        decide("approve", adminId).andExpect { status { isAccepted() } }
    }

    @Test
    fun `이미 처리된 요청은 다시 처리할 수 없다`() {
        decide("approve", reviewerId).andExpect { status { isAccepted() } }

        listOf("approve", "request-changes").forEach { action ->
            decide(action, adminId, """{"reason": "다시 처리"}""").andExpect { error(409, "ERR-APR-01") }
        }
        assertEquals(reviewerId, savedRequest()["reviewer_id"])
    }

    @Test
    fun `취소된 요청은 처리할 수 없다`() {
        jdbcTemplate.update("UPDATE publish_request SET status = 'CANCELED' WHERE publish_request_id = ?", publishRequestId)

        decide("approve", reviewerId).andExpect { error(409, "ERR-APR-01") }
    }

    @Test
    fun `없는 요청은 ERR-DEP-01이다`() {
        decide("approve", reviewerId, publishRequestId = 999999).andExpect { error(404, "ERR-DEP-01") }
    }

    @Test
    fun `토큰이 없거나 비활성 회원이면 401이다`() {
        mockMvc.post("/api/v1/approvals/$publishRequestId/approve").andExpect { error(401, "ERR-COMMON-02") }

        jdbcTemplate.update("UPDATE member SET status = 'INACTIVE' WHERE member_id = ?", reviewerId)
        decide("approve", reviewerId).andExpect { error(401, "ERR-COMMON-02") }
    }

    @Test
    fun `요청자가 담당자면 심사 결과 알림을 한 건만 남긴다`() {
        decide("approve", reviewerId).andExpect { status { isAccepted() } }

        assertEquals(
            listOf(
                Saved(
                    requesterId,
                    "「유류 재고 대시보드」 공개 승인",
                    "공개 심사가 승인되어 사내에 공개되었습니다.",
                    "/apps/$projectId",
                ),
            ),
            savedNotifications(),
        )
    }

    @Test
    fun `승인·보완 요청 결과를 요청자와 담당자에게 알린다`() {
        val expected =
            mapOf(
                "approve" to
                    ("공개 승인" to "공개 심사가 승인되어 사내에 공개되었습니다.\n심사 의견: 의견 approve"),
                "request-changes" to
                    ("보완 요청" to "공개 심사에서 보완을 요청받았습니다. 고친 뒤 다시 공개 요청해 주세요.\n심사 의견: 의견 request-changes"),
            )
        expected.forEach { (action, result) ->
            val appId = insertApp(developerId, "앱 $action", "app-$action")
            val requestId = insertPublishRequest(appId, requesterId)

            decide(action, reviewerId, """{"reason": "의견 $action"}""", requestId).andExpect {
                status { if (action == "approve") isAccepted() else isOk() }
            }

            val (label, content) = result
            assertEquals(
                listOf(requesterId, developerId).map { Saved(it, "「앱 $action」 $label", content, "/apps/$appId") },
                savedNotifications(appId),
            )
        }
    }

    @Test
    fun `긴 심사 의견은 앞부분만 알린다`() {
        decide("request-changes", reviewerId, """{"reason": "${"가".repeat(300)}"}""").andExpect { status { isOk() } }

        assertEquals(
            "공개 심사에서 보완을 요청받았습니다. 고친 뒤 다시 공개 요청해 주세요.\n심사 의견: ${"가".repeat(200)}…",
            savedNotifications().single().content,
        )
    }

    @Test
    fun `관리자도 지금 담당자인 앱의 요청은 요청자가 달라도 처리하지 못하고 알림도 남기지 않는다`() {
        // 담당자 변경 뒤 남은 요청처럼 요청자와 담당자가 다릅니다. 예전에는 담당자 본인이 승인하고 본인 알림만 빠졌습니다(S15P31A406-549).
        val adminAppId = insertApp(adminId, "관리자의 앱", "admin-app")
        val adminAppRequestId = insertPublishRequest(adminAppId, requesterId)

        decide("approve", adminId, publishRequestId = adminAppRequestId).andExpect { error(403, "ERR-COMMON-03") }

        assertEquals(emptyList<Saved>(), savedNotifications(adminAppId))
    }

    @Test
    fun `활동 중이 아닌 요청자에게는 알리지 않는다`() {
        jdbcTemplate.update("UPDATE member SET status = 'INACTIVE' WHERE member_id = ?", requesterId)

        decide("approve", reviewerId).andExpect { status { isAccepted() } }

        assertEquals(emptyList<Saved>(), savedNotifications())
    }

    private fun decide(
        action: String,
        memberId: Long,
        body: String? = null,
        publishRequestId: Long = this.publishRequestId,
    ): ResultActionsDsl =
        mockMvc
            .post("/api/v1/approvals/$publishRequestId/$action") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId))
                if (body != null) {
                    contentType = MediaType.APPLICATION_JSON
                    content = body
                }
            }.also { publishIfAccepted(it, publishRequestId) }

    /** 테스트 트랜잭션 안의 승인은 커밋되지 않아 반영이 시작되지 않으므로 직접 반영합니다. */
    private fun publishIfAccepted(
        result: ResultActionsDsl,
        publishRequestId: Long,
    ) {
        if (result.andReturn().response.status == HttpStatus.ACCEPTED.value()) approvalPublisher.publish(publishRequestId)
    }

    private fun MockMvcResultMatchersDsl.error(
        httpStatus: Int,
        code: String,
    ) {
        status { isEqualTo(httpStatus) }
        jsonPath("$.error.code") { value(code) }
    }

    /** 요청이 테스트 트랜잭션 안에서 바꾼 값을 DB에 쓴 뒤 읽습니다. */
    private fun savedRequest(): Map<String, Any?> {
        entityManager.flush()
        return jdbcTemplate.queryForMap(
            "SELECT status::text AS status, reviewer_id, reviewer_comment, closed_at FROM publish_request WHERE publish_request_id = ?",
            publishRequestId,
        )
    }

    private fun savedApp(): Map<String, Any?> {
        entityManager.flush()
        return jdbcTemplate.queryForMap("SELECT status::text AS status, deploy_image_name FROM app WHERE app_id = ?", projectId)
    }

    private data class Saved(
        val recipientId: Long,
        val title: String,
        val content: String,
        val url: String?,
    )

    /** 앱 상세를 가리키는 알림을 받는 사람 순서로 읽습니다. */
    private fun savedNotifications(appId: Long = projectId): List<Saved> {
        entityManager.flush()
        return jdbcTemplate.query(
            "SELECT recipient_id, title, content, url FROM notification WHERE url = ? ORDER BY recipient_id",
            { rs, _ -> Saved(rs.getLong("recipient_id"), rs.getString("title"), rs.getString("content"), rs.getString("url")) },
            "/apps/$appId",
        )
    }

    private fun insertApp(
        ownerId: Long,
        name: String,
        domain: String,
    ): Long =
        queryForId(
            """
            INSERT INTO app (name, type, category, owner_id, template_id, domain)
            VALUES ('$name', 'FE_ONLY', 'DASHBOARD', $ownerId, $templateId, '$domain') RETURNING app_id
            """.trimIndent(),
        )

    /** 앱마다 승인 대기 요청은 하나뿐입니다(uk_publish_request_app_pending). */
    private fun insertPublishRequest(
        appId: Long,
        requesterId: Long,
    ): Long =
        queryForId(
            """
            INSERT INTO publish_request (app_id, requester_id, image_name, change_log, trivy_result)
            VALUES ($appId, $requesterId, 'gscode/oil-stock:1.0.0', '첫 공개 배포', '${SecurityScanTestData.PASS_JSON}') RETURNING publish_request_id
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
}
