package kr.co.gscode.deployment.approval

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

/**
 * 승인 목록(APR-01)·상세(APR-02)와 공개 심사의 데이터 소스 확인·제외(S15P31A406-150) 통합 테스트입니다.
 * 테스트마다 트랜잭션을 되돌려 DB를 비웁니다.
 */
@IntegrationTest
@Transactional
class ApprovalDataSourceApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val entityManager: EntityManager,
) {
    private var requesterId = 0L
    private var reviewerId = 0L
    private var templateId = 0L
    private var projectId = 0L
    private var salesId = 0L
    private var stockId = 0L
    private var bucketId = 0L

    @BeforeEach
    fun setUp() {
        requesterId = insertMember("requester", "DEVELOPER")
        reviewerId = insertMember("reviewer", "REVIEWER")
        templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('frontend', 'templates/frontend') RETURNING template_id")
        projectId = insertApp("유류 재고 대시보드", "oil-stock")
        salesId = insertDataSource("ATHENA_TABLE", "mart.sales", "{READ}", "판매 실적")
        stockId = insertDataSource("SHARED_RDBMS", "ops.stock", "{READ,UPDATE}", "재고")
        bucketId = insertDataSource("OBJECT_STORAGE", "report-bucket", "{CREATE,READ}", "보고서")
        // 프로젝트 등록 때 고른 데이터 소스입니다. 아직 운영 데이터 권한은 없습니다.
        jdbcTemplate.update("INSERT INTO app_data_source (app_id, data_source_id) VALUES (?, ?)", projectId, salesId)
        jdbcTemplate.update("INSERT INTO app_data_source (app_id, data_source_id) VALUES (?, ?)", projectId, stockId)
    }

    @Test
    fun `승인 상세는 요청된 데이터 소스와 권한을 보여 주고, 첫 공개면 모두 신규다`() {
        val requestId = insertPublishRequest(projectId, "1.0.0", salesId, stockId)

        approval(requestId).andExpect {
            status { isOk() }
            jsonPath("$.data.publishRequestId") { value(requestId) }
            jsonPath("$.data.projectName") { value("유류 재고 대시보드") }
            jsonPath("$.data.imageName") { value("gscode/oil-stock:1.0.0") }
            jsonPath("$.data.changeLog") { value("변경 1.0.0") }
            jsonPath("$.data.firstRelease") { value(true) }
            jsonPath("$.data.status") { value("PENDING") }
            jsonPath("$.data.devServiceUrl") { value("https://oil-stock-dev.gscode.co.kr") }
            jsonPath("$.data.dataSources.length()") { value(2) }
            jsonPath("$.data.dataSources[0].dataSourceId") { value(salesId) }
            jsonPath("$.data.dataSources[0].key") { value("mart.sales") }
            jsonPath("$.data.dataSources[0].isNew") { value(true) }
            jsonPath("$.data.dataSources[0].excluded") { value(false) }
            jsonPath("$.data.dataSources[1].target") { value("SHARED_RDBMS") }
            jsonPath("$.data.dataSources[1].permissions[0]") { value("READ") }
            jsonPath("$.data.dataSources[1].permissions[1]") { value("UPDATE") }
        }
    }

    @Test
    fun `제외한 데이터 소스는 승인 후 앱에 반영되지 않고, 승인된 데이터 소스는 권한 부여 일시를 받는다`() {
        val requestId = insertPublishRequest(projectId, "1.0.0", salesId, stockId, bucketId)

        decide(requestId, "approve", """{"reason": "재고 테이블 쓰기는 이번에 허용하지 않습니다.", "excludedDataSourceIds": [$stockId]}""")
            .andExpect {
                status { isOk() }
                jsonPath("$.data.status") { value("APPROVED") }
            }

        entityManager.flush()
        val excluded =
            jdbcTemplate.queryForList(
                "SELECT data_source_id FROM publish_request_data_source WHERE publish_request_id = ? AND excluded",
                Long::class.java,
                requestId,
            )
        assertEquals(listOf(stockId), excluded)
        val appSources =
            jdbcTemplate.queryForList(
                "SELECT data_source_id, granted_at FROM app_data_source WHERE app_id = ? ORDER BY data_source_id",
                projectId,
            )
        // 등록 때 골랐어도 승인자가 제외한 재고는 앱에서 빠지고, 요청에서 새로 고른 보고서는 들어옵니다.
        assertEquals(listOf(salesId, bucketId), appSources.map { (it["data_source_id"] as Number).toLong() })
        appSources.forEach { assertNotNull(it["granted_at"]) }

        // 공개 요청 상세(DEP-14)에도 제외 여부가 보입니다.
        mockMvc
            .get("/api/v1/publish-requests/$requestId") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(requesterId)) }
            .andExpect {
                jsonPath("$.data.dataSources[?(@.dataSourceId == $stockId)].excluded") { value(true) }
                jsonPath("$.data.dataSources[?(@.dataSourceId == $salesId)].isNew") { value(true) }
            }
    }

    @Test
    fun `다음 요청에서는 직전 승인에서 승인된 데이터 소스만 신규가 아니다`() {
        val firstId = insertPublishRequest(projectId, "1.0.0", salesId, stockId)
        decide(firstId, "approve", """{"reason": "재고 제외", "excludedDataSourceIds": [$stockId]}""").andExpect { status { isOk() } }
        val firstGrantedAt = grantedAt(salesId)

        val secondId = insertPublishRequest(projectId, "1.1.0", salesId, stockId, bucketId)

        approval(secondId).andExpect {
            jsonPath("$.data.firstRelease") { value(false) }
            jsonPath("$.data.dataSources[?(@.dataSourceId == $salesId)].isNew") { value(false) }
            jsonPath("$.data.dataSources[?(@.dataSourceId == $stockId)].isNew") { value(true) }
            jsonPath("$.data.dataSources[?(@.dataSourceId == $bucketId)].isNew") { value(true) }
        }
        decide(secondId, "approve").andExpect { status { isOk() } }
        // 이미 권한을 받은 데이터 소스는 처음 받은 일시를 그대로 둡니다.
        assertEquals(firstGrantedAt, grantedAt(salesId))
        assertNotNull(grantedAt(stockId))
    }

    @Test
    fun `데이터 소스를 제외해 승인할 때는 의견이 있어야 한다`() {
        val requestId = insertPublishRequest(projectId, "1.0.0", salesId, stockId)

        decide(requestId, "approve", """{"excludedDataSourceIds": [$stockId]}""").andExpect { error(400, "ERR-APR-02") }
        decide(requestId, "approve", """{"reason": "  ", "excludedDataSourceIds": [$stockId]}""").andExpect { error(400, "ERR-APR-02") }
        assertEquals("PENDING", requestStatus(requestId))
    }

    @Test
    fun `요청에 없는 데이터 소스를 제외하거나 승인이 아닌 판정에서 제외하면 400이다`() {
        val requestId = insertPublishRequest(projectId, "1.0.0", salesId)

        decide(requestId, "approve", """{"reason": "제외", "excludedDataSourceIds": [$bucketId]}""").andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[0].field") { value("excludedDataSourceIds") }
        }
        decide(requestId, "reject", """{"reason": "반려", "excludedDataSourceIds": [$salesId]}""").andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[0].field") { value("excludedDataSourceIds") }
        }
        assertEquals("PENDING", requestStatus(requestId))
    }

    @Test
    fun `승인 목록은 대기 요청을 오래 기다린 순서로, 데이터 변경 건수와 함께 보여 준다`() {
        val firstId = insertPublishRequest(projectId, "1.0.0", salesId)
        decide(firstId, "approve").andExpect { status { isOk() } }
        val updateId = insertPublishRequest(projectId, "1.1.0", salesId, stockId, bucketId)
        val otherProjectId = insertApp("판매 대시보드", "sales-board")
        val otherId = insertPublishRequest(otherProjectId, "0.1.0")
        jdbcTemplate.update("UPDATE publish_request SET created_at = now() - interval '1 day' WHERE publish_request_id = ?", otherId)

        approvals().andExpect {
            status { isOk() }
            jsonPath("$.page") { value(1) }
            jsonPath("$.totalCount") { value(2) }
            jsonPath("$.data[0].publishRequestId") { value(otherId) }
            jsonPath("$.data[0].firstRelease") { value(true) }
            jsonPath("$.data[0].newDataSourceCount") { value(0) }
            jsonPath("$.data[1].publishRequestId") { value(updateId) }
            jsonPath("$.data[1].projectName") { value("유류 재고 대시보드") }
            jsonPath("$.data[1].imageName") { value("gscode/oil-stock:1.1.0") }
            jsonPath("$.data[1].requester.name") { value("requester") }
            jsonPath("$.data[1].firstRelease") { value(false) }
            jsonPath("$.data[1].newDataSourceCount") { value(2) }
        }
        approvals("projectId" to "$otherProjectId").andExpect {
            jsonPath("$.totalCount") { value(1) }
            jsonPath("$.data[0].publishRequestId") { value(otherId) }
        }
        approvals("size" to "1", "page" to "2").andExpect {
            jsonPath("$.page") { value(2) }
            jsonPath("$.totalCount") { value(2) }
            jsonPath("$.data.length()") { value(1) }
            jsonPath("$.data[0].publishRequestId") { value(updateId) }
        }
    }

    @Test
    fun `처리가 끝난 요청은 상태로 골라 최근에 처리한 순서로 본다`() {
        val approvedId = insertPublishRequest(projectId, "1.0.0", salesId)
        decide(approvedId, "approve").andExpect { status { isOk() } }
        val rejectedId = insertPublishRequest(projectId, "1.1.0")
        decide(rejectedId, "reject", """{"reason": "다시 확인해 주세요"}""").andExpect { status { isOk() } }
        insertPublishRequest(projectId, "1.2.0")
        entityManager.flush()
        jdbcTemplate.update("UPDATE publish_request SET closed_at = now() - interval '1 hour' WHERE publish_request_id = ?", approvedId)

        approvals("status" to "APPROVED,CHANGE_REQUIRED,REJECTED").andExpect {
            jsonPath("$.totalCount") { value(2) }
            jsonPath("$.data[0].publishRequestId") { value(rejectedId) }
            jsonPath("$.data[0].status") { value("REJECTED") }
            jsonPath("$.data[0].reviewer.name") { value("reviewer") }
            jsonPath("$.data[0].reviewerComment") { value("다시 확인해 주세요") }
            jsonPath("$.data[1].publishRequestId") { value(approvedId) }
        }
    }

    @Test
    fun `승인 권한이 없으면 목록과 상세는 403, 잘못된 페이지는 400, 없는 요청은 ERR-DEP-01이다`() {
        val requestId = insertPublishRequest(projectId, "1.0.0")

        approvals(asMember = requesterId).andExpect { error(403, "ERR-COMMON-03") }
        approval(requestId, asMember = requesterId).andExpect { error(403, "ERR-COMMON-03") }
        approvals("size" to "101").andExpect { error(400, "ERR-COMMON-01") }
        approvals("page" to "0").andExpect { error(400, "ERR-COMMON-01") }
        approvals("status" to "UNKNOWN").andExpect { error(400, "ERR-COMMON-01") }
        approval(999999).andExpect { error(404, "ERR-DEP-01") }
    }

    private fun approvals(
        vararg params: Pair<String, String>,
        asMember: Long = reviewerId,
    ): ResultActionsDsl =
        mockMvc.get("/api/v1/approvals") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(asMember))
            params.forEach { (name, value) -> param(name, value) }
        }

    private fun approval(
        publishRequestId: Long,
        asMember: Long = reviewerId,
    ): ResultActionsDsl =
        mockMvc.get("/api/v1/approvals/$publishRequestId") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(asMember)) }

    private fun decide(
        publishRequestId: Long,
        action: String,
        body: String? = null,
    ): ResultActionsDsl =
        mockMvc.post("/api/v1/approvals/$publishRequestId/$action") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(reviewerId))
            if (body != null) {
                contentType = MediaType.APPLICATION_JSON
                content = body
            }
        }

    private fun MockMvcResultMatchersDsl.error(
        httpStatus: Int,
        code: String,
    ) {
        status { isEqualTo(httpStatus) }
        jsonPath("$.error.code") { value(code) }
    }

    private fun requestStatus(publishRequestId: Long): String? {
        entityManager.flush()
        return jdbcTemplate.queryForObject(
            "SELECT status::text FROM publish_request WHERE publish_request_id = ?",
            String::class.java,
            publishRequestId,
        )
    }

    private fun grantedAt(dataSourceId: Long): Any? {
        entityManager.flush()
        return jdbcTemplate
            .queryForList(
                "SELECT granted_at FROM app_data_source WHERE app_id = ? AND data_source_id = ?",
                projectId,
                dataSourceId,
            ).singleOrNull()
            ?.get("granted_at")
    }

    private fun insertApp(
        name: String,
        domain: String,
    ): Long =
        queryForId(
            """
            INSERT INTO app (name, type, category, owner_id, template_id, domain)
            VALUES ('$name', 'FE_BE', 'DASHBOARD', $requesterId, $templateId, '$domain') RETURNING app_id
            """.trimIndent(),
        )

    private fun insertDataSource(
        target: String,
        key: String,
        permission: String,
        displayName: String,
    ): Long =
        queryForId(
            """
            INSERT INTO data_source (target, key, permission, display_name)
            VALUES ('$target', '$key', '$permission', '$displayName') RETURNING data_source_id
            """.trimIndent(),
        )

    /** 공개 요청과 요청한 데이터 소스를 넣습니다. 앱마다 승인 대기 요청은 하나뿐이므로 앞 요청을 처리한 뒤 부릅니다. */
    private fun insertPublishRequest(
        appId: Long,
        version: String,
        vararg dataSourceIds: Long,
    ): Long {
        entityManager.flush()
        val domain = jdbcTemplate.queryForObject("SELECT domain FROM app WHERE app_id = ?", String::class.java, appId)
        val id =
            queryForId(
                """
                INSERT INTO publish_request (app_id, requester_id, image_name, change_log)
                VALUES ($appId, $requesterId, 'gscode/$domain:$version', '변경 $version') RETURNING publish_request_id
                """.trimIndent(),
            )
        dataSourceIds.forEach {
            jdbcTemplate.update("INSERT INTO publish_request_data_source (publish_request_id, data_source_id) VALUES (?, ?)", id, it)
        }
        return id
    }

    private fun insertMember(
        name: String,
        role: String,
    ): Long =
        queryForId(
            """
            INSERT INTO member (name, sso_subject, employee_no, email, role)
            VALUES ('$name', 'sso-$name', 'EMP-$name', '$name@example.com', '$role') RETURNING member_id
            """.trimIndent(),
        )

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))
}
