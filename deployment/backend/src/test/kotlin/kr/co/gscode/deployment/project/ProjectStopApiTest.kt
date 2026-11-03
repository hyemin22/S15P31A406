package kr.co.gscode.deployment.project

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.global.error.ErrorCode
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MockMvcResultMatchersDsl
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** PROJ-16 담당 현업자의 운영 중지(S15P31A406-240) 통합 테스트입니다. 운영 관리 내부 API(INT-14)는 [FakeOpsStopClient]로 바꿉니다. */
@IntegrationTest
@Transactional
class ProjectStopApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val opsStop: FakeOpsStopClient,
) {
    private var ownerId = 0L
    private var otherId = 0L
    private var adminId = 0L
    private var templateId = 0L

    @BeforeEach
    fun setUp() {
        opsStop.reset()
        ownerId = insertMember("owner", "DEVELOPER")
        otherId = insertMember("other", "DEVELOPER")
        adminId = insertMember("admin", "ADMIN")
        templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
    }

    @Test
    fun `담당 현업자가 운영 중인 앱의 운영 중지를 운영 관리에 맡기고 202로 시작 기록을 돌려준다`() {
        val projectId = insertApp("sales", "OPERATING")

        stop(ownerId, projectId, "부서 업무 종료").andExpect {
            status { isAccepted() }
            jsonPath("$.data.projectId") { value(projectId) }
            jsonPath("$.data.eventId") { value(FakeOpsStopClient.EVENT_ID) }
            jsonPath("$.data.startedAt") { exists() }
        }

        assertEquals(listOf(FakeOpsStopClient.Request(projectId, ownerId, "부서 업무 종료")), opsStop.requests)
    }

    @Test
    fun `담당자가 아니면 관리자라도 403이고, 운영 중이 아니면 ERR-PROJ-14, 사유가 없으면 400이다`() {
        val operating = insertApp("sales", "OPERATING")
        val developing = insertApp("draft", "DEVELOPING")
        val stopped = insertApp("old", "STOPPED")

        stop(otherId, operating, "사유").andExpect { error(403, ErrorCode.FORBIDDEN.code) }
        stop(adminId, operating, "사유").andExpect { error(403, ErrorCode.FORBIDDEN.code) }
        stop(ownerId, developing, "사유").andExpect { error(409, "ERR-PROJ-14") }
        stop(ownerId, stopped, "사유").andExpect { error(409, "ERR-PROJ-14") }
        stop(ownerId, 999_999, "사유").andExpect { error(404, "ERR-PROJ-01") }
        stop(ownerId, operating, " ").andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[0].field") { value("reason") }
        }
        stop(ownerId, operating, "가".repeat(501)).andExpect { error(400, "ERR-COMMON-01") }

        assertTrue(opsStop.requests.isEmpty())
    }

    @Test
    fun `운영 관리 작업이 진행 중이면 ERR-SVC-01이고, 운영 관리가 거절하거나 실패하면 그 오류를 돌려준다`() {
        val running = insertApp("sales", "OPERATING")
        jdbcTemplate.update("INSERT INTO lifecycle_event (app_id, event_type, actor_id) VALUES (?, 'STOP_STARTED', ?)", running, ownerId)
        stop(ownerId, running, "사유").andExpect { error(409, "ERR-SVC-01") }
        assertTrue(opsStop.requests.isEmpty())

        val projectId = insertApp("orders", "OPERATING")
        opsStop.failure = ErrorCode.EXTERNAL_SYSTEM_ERROR
        stop(ownerId, projectId, "사유").andExpect { error(502, "ERR-COMMON-07") }
    }

    @Test
    fun `앱 상세는 중지가 진행 중인 운영 앱을 담당자와 관리자에게만 stopping으로 알린다`() {
        val projectId = insertApp("sales", "OPERATING")
        detail(ownerId, projectId).andExpect { jsonPath("$.data.stopping") { value(false) } }

        jdbcTemplate.update("INSERT INTO lifecycle_event (app_id, event_type, actor_id) VALUES (?, 'STOP_STARTED', ?)", projectId, ownerId)

        detail(ownerId, projectId).andExpect { jsonPath("$.data.stopping") { value(true) } }
        detail(adminId, projectId).andExpect { jsonPath("$.data.stopping") { value(true) } }
        detail(otherId, projectId).andExpect { jsonPath("$.data.stopping") { value(false) } }
    }

    @Test
    fun `담당자가 중지한 앱의 중단 정보는 담당자 중지로 표시하고 담당자가 적은 사유를 준다`() {
        val projectId = insertApp("sales", "STOPPED")
        jdbcTemplate.update(
            "INSERT INTO lifecycle_event (app_id, event_type, actor_id, detail) VALUES (?, 'STOP_STARTED', ?, '부서 업무 종료')",
            projectId,
            ownerId,
        )
        jdbcTemplate.update("INSERT INTO lifecycle_event (app_id, event_type, actor_id) VALUES (?, 'STOPPED', ?)", projectId, ownerId)

        detail(ownerId, projectId).andExpect {
            jsonPath("$.data.stop.byOwner") { value(true) }
            jsonPath("$.data.stop.byAdmin") { value(false) }
            jsonPath("$.data.stop.reason") { value("부서 업무 종료") }
        }
    }

    private fun stop(
        memberId: Long,
        projectId: Long,
        reason: String,
    ): ResultActionsDsl =
        mockMvc.post("/api/v1/projects/$projectId/stop") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId))
            contentType = MediaType.APPLICATION_JSON
            content = """{"reason":"$reason"}"""
        }

    private fun detail(
        memberId: Long,
        projectId: Long,
    ): ResultActionsDsl =
        mockMvc.get("/api/v1/projects/$projectId") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId)) }

    private fun MockMvcResultMatchersDsl.error(
        httpStatus: Int,
        code: String,
    ) {
        status { isEqualTo(httpStatus) }
        jsonPath("$.error.code") { value(code) }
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

    private fun insertApp(
        domain: String,
        status: String,
    ): Long =
        queryForId(
            """
            INSERT INTO app (name, type, category, owner_id, template_id, domain, status, develop_image_name, deploy_image_name)
            VALUES ('앱-$domain', 'FE_BE', 'DASHBOARD', $ownerId, $templateId, '$domain', '$status', 'apps/$domain:dev', 'apps/$domain:prod')
            RETURNING app_id
            """.trimIndent(),
        )

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))
}
