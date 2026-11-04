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
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * 승인 목록(APR-01)·상세(APR-02)와 공개 심사의 데이터 소스 확인(S15P31A406-150) 통합 테스트입니다.
 * 테스트마다 트랜잭션을 되돌려 DB를 비웁니다.
 */
@IntegrationTest
@Transactional
class ApprovalDataSourceApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val entityManager: EntityManager,
    @Autowired private val approvalPublisher: ApprovalPublisher,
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
            jsonPath("$.data.devServiceUrl") { value("https://oil-stock.dev.gscode.co.kr") }
            jsonPath("$.data.dataSources.length()") { value(2) }
            jsonPath("$.data.dataSources[0].dataSourceId") { value(salesId) }
            jsonPath("$.data.dataSources[0].key") { value("mart.sales") }
            jsonPath("$.data.dataSources[0].isNew") { value(true) }
            jsonPath("$.data.dataSources[1].target") { value("SHARED_RDBMS") }
            jsonPath("$.data.dataSources[1].permissions[0]") { value("READ") }
            jsonPath("$.data.dataSources[1].permissions[1]") { value("UPDATE") }
            jsonPath("$.data.accessScope.companyWide") { value(true) }
            jsonPath("$.data.accessScope.departments") { isEmpty() }
            jsonPath("$.data.accessScope.members") { isEmpty() }
        }
    }

    @Test
    fun `승인 상세는 요청에서 고른 공개 범위를 보여 준다`() {
        val requestId = insertPublishRequest(projectId, "1.0.0")
        jdbcTemplate.update("UPDATE publish_request SET access_company_wide = false WHERE publish_request_id = ?", requestId)
        jdbcTemplate.update("INSERT INTO publish_request_access_department (publish_request_id, department) VALUES (?, '재무팀')", requestId)
        jdbcTemplate.update(
            "INSERT INTO publish_request_access_member (publish_request_id, member_id) VALUES (?, ?)",
            requestId,
            requesterId,
        )

        approval(requestId).andExpect {
            status { isOk() }
            jsonPath("$.data.accessScope.companyWide") { value(false) }
            jsonPath("$.data.accessScope.departments[0]") { value("재무팀") }
            jsonPath("$.data.accessScope.members[0].memberId") { value(requesterId) }
            jsonPath("$.data.accessScope.members[0].name") { value("requester") }
        }
    }

    @Test
    fun `승인하면 요청한 데이터 소스 전부가 앱에 반영되고 권한 부여 일시를 받는다`() {
        // 재고는 프로젝트 등록 때 골랐지만 이번 요청에서 뺐고, 보고서는 요청에서 새로 골랐습니다.
        val requestId = insertPublishRequest(projectId, "1.0.0", salesId, bucketId)

        decide(requestId, "approve").andExpect {
            status { isAccepted() }
            jsonPath("$.data.status") { value("PROMOTING") }
        }

        entityManager.flush()
        val appSources =
            jdbcTemplate.queryForList(
                "SELECT data_source_id, granted_at FROM app_data_source WHERE app_id = ? ORDER BY data_source_id",
                projectId,
            )
        assertEquals(listOf(salesId, bucketId), appSources.map { (it["data_source_id"] as Number).toLong() })
        appSources.forEach { assertNotNull(it["granted_at"]) }

        // 공개 요청 상세(DEP-14)에도 요청한 데이터 소스와 신규 여부가 보입니다.
        mockMvc
            .get("/api/v1/publish-requests/$requestId") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(requesterId)) }
            .andExpect {
                jsonPath("$.data.dataSources.length()") { value(2) }
                jsonPath("$.data.dataSources[?(@.dataSourceId == $bucketId)].isNew") { value(true) }
                jsonPath("$.data.dataSources[?(@.dataSourceId == $bucketId)].permissions[0]") { value("CREATE") }
            }
    }

    @Test
    fun `다음 요청에서는 직전 승인 요청에 있던 데이터 소스만 신규가 아니다`() {
        val firstId = insertPublishRequest(projectId, "1.0.0", salesId)
        decide(firstId, "approve").andExpect { status { isAccepted() } }
        val firstGrantedAt = grantedAt(salesId)

        val secondId = insertPublishRequest(projectId, "1.1.0", salesId, stockId, bucketId)

        approval(secondId).andExpect {
            jsonPath("$.data.firstRelease") { value(false) }
            jsonPath("$.data.dataSources[?(@.dataSourceId == $salesId)].isNew") { value(false) }
            jsonPath("$.data.dataSources[?(@.dataSourceId == $stockId)].isNew") { value(true) }
            jsonPath("$.data.dataSources[?(@.dataSourceId == $bucketId)].isNew") { value(true) }
        }
        decide(secondId, "approve").andExpect { status { isAccepted() } }
        // 이미 권한을 받은 데이터 소스는 처음 받은 일시를 그대로 둡니다.
        assertEquals(firstGrantedAt, grantedAt(salesId))
        assertNotNull(grantedAt(stockId))
    }

    @Test
    fun `보완 요청은 앱의 데이터 소스를 바꾸지 않는다`() {
        val requestId = insertPublishRequest(projectId, "1.0.0", bucketId)

        decide(requestId, "request-changes", """{"reason": "보고서 버킷 쓰기 권한은 허용하기 어렵습니다."}""")
            .andExpect { status { isOk() } }

        assertEquals("CHANGE_REQUIRED", requestStatus(requestId))
        val appSources =
            jdbcTemplate.queryForList(
                "SELECT data_source_id FROM app_data_source WHERE app_id = ? AND granted_at IS NULL ORDER BY data_source_id",
                Long::class.java,
                projectId,
            )
        assertEquals(listOf(salesId, stockId), appSources)
    }

    @Test
    fun `승인 목록은 대기 요청을 오래 기다린 순서로, 데이터 변경 건수와 함께 보여 준다`() {
        val firstId = insertPublishRequest(projectId, "1.0.0", salesId)
        decide(firstId, "approve").andExpect { status { isAccepted() } }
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
        // 반려는 없앤 판정이지만(S15P31A406-289) 지난 반려 기록은 목록에 그대로 보입니다.
        val rejectedId = insertPublishRequest(projectId, "0.9.0")
        jdbcTemplate.update(
            """
            UPDATE publish_request SET status = 'REJECTED', reviewer_id = ?, reviewer_comment = '데이터 범위가 넓습니다',
                closed_at = now() - interval '2 hours'
            WHERE publish_request_id = ?
            """.trimIndent(),
            reviewerId,
            rejectedId,
        )
        val approvedId = insertPublishRequest(projectId, "1.0.0", salesId)
        decide(approvedId, "approve").andExpect { status { isAccepted() } }
        val changeId = insertPublishRequest(projectId, "1.1.0")
        decide(changeId, "request-changes", """{"reason": "다시 확인해 주세요"}""").andExpect { status { isOk() } }
        insertPublishRequest(projectId, "1.2.0")
        entityManager.flush()
        jdbcTemplate.update("UPDATE publish_request SET closed_at = now() - interval '1 hour' WHERE publish_request_id = ?", approvedId)

        approvals("status" to "APPROVED,CHANGE_REQUIRED,REJECTED").andExpect {
            jsonPath("$.totalCount") { value(3) }
            jsonPath("$.data[0].publishRequestId") { value(changeId) }
            jsonPath("$.data[0].status") { value("CHANGE_REQUIRED") }
            jsonPath("$.data[0].reviewer.name") { value("reviewer") }
            jsonPath("$.data[0].reviewerComment") { value("다시 확인해 주세요") }
            jsonPath("$.data[1].publishRequestId") { value(approvedId) }
            jsonPath("$.data[2].publishRequestId") { value(rejectedId) }
            jsonPath("$.data[2].status") { value("REJECTED") }
            jsonPath("$.data[2].reviewerComment") { value("데이터 범위가 넓습니다") }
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
        mockMvc
            .post("/api/v1/approvals/$publishRequestId/$action") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(reviewerId))
                if (body != null) {
                    contentType = MediaType.APPLICATION_JSON
                    content = body
                }
            }.also {
                // 테스트 트랜잭션 안의 승인은 커밋되지 않아 반영이 시작되지 않으므로 직접 반영합니다.
                if (it.andReturn().response.status == HttpStatus.ACCEPTED.value()) approvalPublisher.publish(publishRequestId)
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
                INSERT INTO publish_request (app_id, requester_id, image_name, change_log, trivy_result)
                VALUES ($appId, $requesterId, 'gscode/$domain:$version', '변경 $version', '${SecurityScanTestData.PASS_JSON}')
                RETURNING publish_request_id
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
            INSERT INTO member (name, sso_subject, email, role)
            VALUES ('$name', 'sso-$name', '$name@example.com', '$role') RETURNING member_id
            """.trimIndent(),
        )

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))
}
