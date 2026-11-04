package kr.co.gscode.deployment.approval

import jakarta.persistence.EntityManager
import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.approval.service.ApprovalPublisher
import kr.co.gscode.deployment.manifest.FakeDeployManifestStore
import kr.co.gscode.deployment.securityscan.SecurityScanTestData.passSecurityScan
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockHttpServletRequestDsl
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * 공개된 버전과 같은 버전의 공개 요청·승인(S15P31A406-423) 통합 테스트입니다. 코드는 그대로이고 공개 범위·사용 데이터만 바꾸는 요청이라,
 * 승인해도 이미지·release·주소는 그대로 두고(배포 정의 커밋 없음) 공개 범위와 데이터 권한만 새 요청 값으로 바꿉니다.
 */
@IntegrationTest
@Transactional
class SameVersionApprovalTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val entityManager: EntityManager,
    @Autowired private val store: FakeDeployManifestStore,
    @Autowired private val approvalPublisher: ApprovalPublisher,
) {
    private var ownerId = 0L
    private var reviewerId = 0L
    private var projectId = 0L
    private var salesId = 0L
    private var stockId = 0L
    private var previousApprovalId = 0L
    private val directory: String
        get() = "apps/oil-stock-$projectId"
    private val releaseFile: String
        get() = "$directory/releases/$projectId-r1/values.yaml"

    @BeforeEach
    fun setUp() {
        store.reset()
        store.enabled = true
        ownerId = insertMember("owner", "DEVELOPER", "생산기획팀")
        reviewerId = insertMember("reviewer", "REVIEWER", "정보보호팀")
        val templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('frontend', 'templates/frontend') RETURNING template_id")
        projectId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain, repo_url, status)
                VALUES ('유류 재고 대시보드', 'FE_ONLY', 'DASHBOARD', $ownerId, $templateId, 'oil-stock', 'gscode-apps/oil-stock', 'OPERATING')
                RETURNING app_id
                """.trimIndent(),
            )
        jdbcTemplate.update(
            "UPDATE app SET develop_image_name = ?, deploy_image_name = ? WHERE app_id = ?",
            image("1"),
            image("1"),
            projectId,
        )
        salesId = insertDataSource("mart.sales_daily", "일별 판매 실적")
        stockId = insertDataSource("mart.stock_daily", "일별 재고")
        jdbcTemplate.update("INSERT INTO app_data_source (app_id, data_source_id, granted_at) VALUES (?, ?, now())", projectId, salesId)
        // 지금 공개된 버전은 사내 전체에 열린 직전 승인 요청입니다.
        previousApprovalId =
            queryForId(
                """
                INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status, reviewer_id, closed_at)
                VALUES ($projectId, $ownerId, '${image("1")}', '첫 공개', 'APPROVED', $reviewerId, now()) RETURNING publish_request_id
                """.trimIndent(),
            )
        // 승인 직후라 확인용·공개 주소가 같은 release를 가리킵니다.
        store.files["$directory/routing.yaml"] = "dev:\n  release: $projectId-r1\nprod:\n  release: $projectId-r1\n"
        store.files[releaseFile] = "release: $projectId-r1\nnamespace: app-$projectId\nimage: ${image("1")}\n"
    }

    @Test
    fun `같은 버전을 승인하면 이미지·release·주소는 그대로 두고 공개 범위와 데이터 권한만 바꾼다`() {
        val routingBefore = store.files["$directory/routing.yaml"]
        val releaseBefore = store.files[releaseFile]
        release(image("1"), "[$stockId]", """{"departments": ["생산기획팀"]}""").andExpect { status { isAccepted() } }
        val publishRequestId = latestRequestId()

        mockMvc.get("/api/v1/approvals/$publishRequestId") { auth(reviewerId, PlatformRole.REVIEWER) }.andExpect {
            jsonPath("$.data.sameVersion") { value(true) }
            jsonPath("$.data.firstRelease") { value(false) }
            jsonPath("$.data.dataSources[0].dataSourceId") { value(stockId) }
            jsonPath("$.data.dataSources[0].isNew") { value(true) }
        }
        mockMvc.get("/api/v1/approvals?status=PENDING") { auth(reviewerId, PlatformRole.REVIEWER) }.andExpect {
            jsonPath("$.data[0].publishRequestId") { value(publishRequestId) }
            jsonPath("$.data[0].sameVersion") { value(true) }
        }
        mockMvc.get("/api/v1/publish-requests/$publishRequestId") { auth(ownerId) }.andExpect {
            jsonPath("$.data.sameVersion") { value(true) }
        }

        approve(publishRequestId).andExpect {
            status { isAccepted() }
            jsonPath("$.data.status") { value("PROMOTING") }
        }

        entityManager.flush()
        assertEquals(listOf("OPERATING", image("1")), appRow())
        assertEquals(routingBefore, store.files["$directory/routing.yaml"])
        assertEquals(releaseBefore, store.files[releaseFile])
        assertEquals(0, store.commits.size, "같은 버전은 승격 커밋을 하지 않습니다.")
        // 데이터 권한은 새 요청 값(일별 재고만)으로 바뀌고 권한 부여 일시를 받습니다.
        val sources = jdbcTemplate.queryForList("SELECT data_source_id, granted_at FROM app_data_source WHERE app_id = ?", projectId)
        assertEquals(listOf(stockId), sources.map { (it["data_source_id"] as Number).toLong() })
        assertNotNull(sources.single()["granted_at"])
        // 앱의 공개 범위는 가장 최근 승인 요청의 값이므로 새 요청의 부서 범위가 됩니다.
        assertEquals(publishRequestId, latestApprovedId())
        assertEquals(
            listOf("생산기획팀"),
            jdbcTemplate.queryForList(
                "SELECT department FROM publish_request_access_department WHERE publish_request_id = ?",
                String::class.java,
                publishRequestId,
            ),
        )
        mockMvc.get("/api/v1/publish-requests/$previousApprovalId") { auth(ownerId) }.andExpect {
            jsonPath("$.data.sameVersion") { value(false) }
        }
    }

    @Test
    fun `같은 버전이어도 확인용 배포를 하지 않은 버전은 ERR-DEP-09로 거절한다`() {
        release(image("2"), "[]", """{"companyWide": true}""").andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-DEP-09") }
        }
        jdbcTemplate.update("UPDATE app SET develop_image_name = NULL WHERE app_id = ?", projectId)
        entityManager.clear()
        release(image("1"), "[]", """{"companyWide": true}""").andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-DEP-09") }
        }
    }

    @Test
    fun `같은 버전 요청이 심사 중이면 다시 요청할 수 없다`() {
        release(image("1"), "[]", """{"companyWide": true}""").andExpect { status { isAccepted() } }
        release(image("1"), "[]", """{"companyWide": true}""").andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-DEP-03") }
        }
    }

    private fun release(
        imageName: String,
        dataSourceIds: String,
        accessScope: String,
    ): ResultActionsDsl =
        mockMvc.post("/api/v1/projects/$projectId/deployments/release") {
            auth(ownerId)
            contentType = MediaType.APPLICATION_JSON
            content =
                """{"imageName": "$imageName", "changeLog": "공개 범위를 생산기획팀으로 좁힘", "dataSourceIds": $dataSourceIds, "accessScope": $accessScope}"""
        }

    private fun approve(publishRequestId: Long): ResultActionsDsl {
        // 영속성 컨텍스트의 요청을 SQL로 바꾼 결과로 다시 읽게 합니다.
        entityManager.flush()
        jdbcTemplate.passSecurityScan(publishRequestId)
        entityManager.clear()
        return mockMvc
            .post("/api/v1/approvals/$publishRequestId/approve") {
                auth(reviewerId, PlatformRole.REVIEWER)
                contentType = MediaType.APPLICATION_JSON
                content = "{}"
            }.also {
                // 테스트 트랜잭션 안의 승인은 커밋되지 않아 반영이 시작되지 않으므로 직접 반영합니다.
                if (it.andReturn().response.status == HttpStatus.ACCEPTED.value()) approvalPublisher.publish(publishRequestId)
            }
    }

    private fun MockHttpServletRequestDsl.auth(
        memberId: Long,
        role: PlatformRole = PlatformRole.DEVELOPER,
    ) {
        header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId, setOf(role)))
    }

    private fun latestRequestId(): Long = queryForId("SELECT max(publish_request_id) FROM publish_request WHERE app_id = $projectId")

    private fun latestApprovedId(): Long =
        queryForId("SELECT max(publish_request_id) FROM publish_request WHERE app_id = $projectId AND status = 'APPROVED'")

    private fun appRow(): List<String?> =
        jdbcTemplate
            .queryForMap("SELECT status::text AS status, deploy_image_name FROM app WHERE app_id = ?", projectId)
            .let { listOf(it["status"] as String?, it["deploy_image_name"] as String?) }

    private fun image(digestFill: String) = "registry.example.com/apps/oil-stock-$projectId@sha256:${digestFill.repeat(64)}"

    private fun insertDataSource(
        key: String,
        displayName: String,
    ): Long =
        queryForId(
            "INSERT INTO data_source (target, key, permission, display_name) " +
                "VALUES ('ATHENA_TABLE', '$key', '{READ}', '$displayName') RETURNING data_source_id",
        )

    private fun insertMember(
        name: String,
        role: String,
        department: String,
    ): Long =
        queryForId(
            "INSERT INTO member (name, sso_subject, email, role, department) " +
                "VALUES ('$name', 'sso-$name', '$name@example.com', '$role', '$department') RETURNING member_id",
        )

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))
}
