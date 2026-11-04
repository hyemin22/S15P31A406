package kr.co.gscode.deployment.publish

import jakarta.persistence.EntityManager
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** DEP-14 공개 배포 요청 상세와 DEP-05 공개 배포 요청 취소 통합 테스트입니다. */
@IntegrationTest
@Transactional
class PublishRequestApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val entityManager: EntityManager,
) {
    private var requesterId = 0L
    private var otherId = 0L
    private var adminId = 0L
    private var reviewerId = 0L
    private var projectId = 0L
    private var dataSourceId = 0L
    private var publishRequestId = 0L

    @BeforeEach
    fun setUp() {
        requesterId = insertMember("requester", "DEVELOPER")
        otherId = insertMember("other", "DEVELOPER")
        adminId = insertMember("admin", "ADMIN")
        reviewerId = insertMember("reviewer", "REVIEWER")
        val templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('frontend', 'templates/frontend') RETURNING template_id")
        projectId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain, develop_image_name)
                VALUES ('유류 재고 대시보드', 'FE_ONLY', 'DASHBOARD', $requesterId, $templateId, 'oil-stock', 'gscode/oil-stock:12')
                RETURNING app_id
                """.trimIndent(),
            )
        dataSourceId =
            queryForId(
                """
                INSERT INTO data_source (target, key, permission, display_name)
                VALUES ('ATHENA_TABLE', 'mart.sales_daily', '{READ}', '일별 판매 실적') RETURNING data_source_id
                """.trimIndent(),
            )
        publishRequestId =
            queryForId(
                """
                INSERT INTO publish_request (app_id, requester_id, image_name, change_log)
                VALUES ($projectId, $requesterId, 'gscode/oil-stock:12', '로그인 추가') RETURNING publish_request_id
                """.trimIndent(),
            )
        jdbcTemplate.update(
            "INSERT INTO publish_request_data_source (publish_request_id, data_source_id) VALUES (?, ?)",
            publishRequestId,
            dataSourceId,
        )
    }

    @Test
    fun `DEP-14 요청 내용, 상태, 공개·확인용 주소를 돌려준다`() {
        detail(requesterId).andExpect {
            status { isOk() }
            jsonPath("$.data.publishRequestId") { value(publishRequestId) }
            jsonPath("$.data.projectId") { value(projectId) }
            jsonPath("$.data.projectName") { value("유류 재고 대시보드") }
            jsonPath("$.data.status") { value("PENDING") }
            jsonPath("$.data.imageName") { value("gscode/oil-stock:12") }
            jsonPath("$.data.changeLog") { value("로그인 추가") }
            jsonPath("$.data.dataSources[0].dataSourceId") { value(dataSourceId) }
            jsonPath("$.data.dataSources[0].displayName") { value("일별 판매 실적") }
            jsonPath("$.data.dataSources[0].target") { value("ATHENA_TABLE") }
            jsonPath("$.data.requester.memberId") { value(requesterId) }
            jsonPath("$.data.reviewer") { value(null) }
            jsonPath("$.data.reviewerComment") { value(null) }
            jsonPath("$.data.requestedAt") { isNotEmpty() }
            jsonPath("$.data.closedAt") { value(null) }
            jsonPath("$.data.serviceUrl") { value("https://oil-stock.gscode.co.kr") }
            jsonPath("$.data.devServiceUrl") { value("https://oil-stock.dev.gscode.co.kr") }
            // 공개 범위 기능 전에 만든 요청(범위 행 없음)은 사내 전체입니다.
            jsonPath("$.data.accessScope.companyWide") { value(true) }
            jsonPath("$.data.accessScope.departments") { isEmpty() }
            jsonPath("$.data.accessScope.members") { isEmpty() }
        }
    }

    @Test
    fun `DEP-14 요청에서 고른 공개 범위를 이름순으로 돌려준다`() {
        jdbcTemplate.update("UPDATE member SET department = '재무팀' WHERE member_id = ?", otherId)
        jdbcTemplate.update("UPDATE publish_request SET access_company_wide = false WHERE publish_request_id = ?", publishRequestId)
        for (department in listOf("재무팀", "영업팀")) {
            jdbcTemplate.update(
                "INSERT INTO publish_request_access_department (publish_request_id, department) VALUES (?, ?)",
                publishRequestId,
                department,
            )
        }
        for (memberId in listOf(otherId, adminId)) {
            jdbcTemplate.update(
                "INSERT INTO publish_request_access_member (publish_request_id, member_id) VALUES (?, ?)",
                publishRequestId,
                memberId,
            )
        }

        detail(requesterId).andExpect {
            status { isOk() }
            jsonPath("$.data.accessScope.companyWide") { value(false) }
            jsonPath("$.data.accessScope.departments[0]") { value("영업팀") }
            jsonPath("$.data.accessScope.departments[1]") { value("재무팀") }
            jsonPath("$.data.accessScope.members[0].memberId") { value(adminId) }
            jsonPath("$.data.accessScope.members[0].name") { value("admin") }
            jsonPath("$.data.accessScope.members[0].department") { value(null) }
            jsonPath("$.data.accessScope.members[1].memberId") { value(otherId) }
            jsonPath("$.data.accessScope.members[1].department") { value("재무팀") }
        }
    }

    @Test
    fun `DEP-14 판정된 요청은 승인자와 의견을 함께 돌려준다`() {
        jdbcTemplate.update(
            """
            UPDATE publish_request SET status = 'REJECTED', reviewer_id = ?, reviewer_comment = '데이터 범위를 줄여 주세요.', closed_at = now()
            WHERE publish_request_id = ?
            """.trimIndent(),
            adminId,
            publishRequestId,
        )

        detail(requesterId).andExpect {
            status { isOk() }
            jsonPath("$.data.status") { value("REJECTED") }
            jsonPath("$.data.reviewer.memberId") { value(adminId) }
            jsonPath("$.data.reviewer.name") { value("admin") }
            jsonPath("$.data.reviewerComment") { value("데이터 범위를 줄여 주세요.") }
            jsonPath("$.data.closedAt") { isNotEmpty() }
        }
    }

    @Test
    fun `DEP-14 없는 요청은 ERR-DEP-01, 토큰이 없으면 ERR-COMMON-02다`() {
        mockMvc
            .get("/api/v1/publish-requests/999999") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(requesterId)) }
            .andExpect { error(404, "ERR-DEP-01") }
        mockMvc.get("/api/v1/publish-requests/$publishRequestId").andExpect { error(401, "ERR-COMMON-02") }
    }

    @Test
    fun `DEP-14 요청자, 승인자, 관리자는 보고 관계없는 현업자는 ERR-COMMON-03이다`() {
        for (viewer in listOf(requesterId, reviewerId, adminId)) {
            detail(viewer).andExpect {
                status { isOk() }
                jsonPath("$.data.publishRequestId") { value(publishRequestId) }
            }
        }
        detail(otherId).andExpect { error(403, "ERR-COMMON-03") }
    }

    @Test
    fun `DEP-14 앱을 넘겨받은 담당 현업자는 보고 앱을 넘긴 요청자도 계속 본다`() {
        val newOwnerId = insertMember("new-owner", "DEVELOPER")
        jdbcTemplate.update("UPDATE app SET owner_id = ? WHERE app_id = ?", newOwnerId, projectId)

        detail(newOwnerId).andExpect { status { isOk() } }
        detail(requesterId).andExpect { status { isOk() } }
    }

    @Test
    fun `DEP-14 활동 중이 아닌 회원은 ERR-COMMON-02다`() {
        jdbcTemplate.update("UPDATE member SET status = 'INACTIVE' WHERE member_id = ?", requesterId)

        detail(requesterId).andExpect { error(401, "ERR-COMMON-02") }
    }

    @Test
    fun `DEP-05 요청자가 취소하면 CANCELED로 끝나고 승인자는 비어 있다`() {
        cancel(requesterId).andExpect {
            status { isOk() }
            jsonPath("$.data.publishRequestId") { value(publishRequestId) }
            jsonPath("$.data.status") { value("CANCELED") }
            jsonPath("$.data.reviewer") { value(null) }
            jsonPath("$.data.closedAt") { isNotEmpty() }
        }

        val saved = savedRequest()
        assertEquals("CANCELED", saved["status"])
        assertNull(saved["reviewer_id"])
        assertNotNull(saved["closed_at"])
    }

    @Test
    fun `DEP-05 취소하면 같은 앱에 다시 공개 배포를 요청할 수 있다`() {
        cancel(requesterId).andExpect { status { isOk() } }

        mockMvc
            .post("/api/v1/projects/$projectId/deployments/release") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(requesterId))
                contentType = MediaType.APPLICATION_JSON
                content = """{"imageName": "gscode/oil-stock:12", "changeLog": "다시 요청", "accessScope": {"companyWide": true}}"""
            }.andExpect { status { isAccepted() } }
    }

    @Test
    fun `DEP-05 요청자가 아니면 관리자라도 취소할 수 없다`() {
        cancel(otherId).andExpect { error(403, "ERR-COMMON-03") }
        cancel(adminId).andExpect { error(403, "ERR-COMMON-03") }

        assertEquals("PENDING", savedRequest()["status"])
    }

    @Test
    fun `DEP-05 승인 대기가 아닌 요청은 ERR-DEP-05다`() {
        cancel(requesterId).andExpect { status { isOk() } }
        cancel(requesterId).andExpect { error(409, "ERR-DEP-05") }

        entityManager.flush()
        jdbcTemplate.update("UPDATE publish_request SET status = 'APPROVED' WHERE publish_request_id = ?", publishRequestId)
        entityManager.clear()
        cancel(requesterId).andExpect { error(409, "ERR-DEP-05") }
    }

    @Test
    fun `DEP-05 없는 요청은 ERR-DEP-01이다`() {
        mockMvc
            .post("/api/v1/publish-requests/999999/cancel") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(requesterId)) }
            .andExpect { error(404, "ERR-DEP-01") }
    }

    private fun detail(memberId: Long): ResultActionsDsl =
        mockMvc.get("/api/v1/publish-requests/$publishRequestId") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId)) }

    private fun cancel(memberId: Long): ResultActionsDsl =
        mockMvc.post("/api/v1/publish-requests/$publishRequestId/cancel") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId))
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
            "SELECT status::text AS status, reviewer_id, closed_at FROM publish_request WHERE publish_request_id = ?",
            publishRequestId,
        )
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
