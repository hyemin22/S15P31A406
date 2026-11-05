package kr.co.gscode.deployment.securityscan

import jakarta.persistence.EntityManager
import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.jenkins.FakeJenkinsClient
import kr.co.gscode.deployment.jenkins.PipelineReport
import kr.co.gscode.deployment.jenkins.PipelineRun
import kr.co.gscode.deployment.jenkins.PipelineStatus
import kr.co.gscode.deployment.manifest.FakeDeployManifestStore
import kr.co.gscode.deployment.webhook.WebhookTokenInterceptor
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 공개 요청 보안 검사(Trivy, ADR 0047 결정 2·4) 통합 테스트입니다. 공개 요청(DEP-02) 뒤 Job 실행, 결과 수신(HOOK-05),
 * 승인 조건(APR-03), 보안 검사 다시 하기(APR-06)를 봅니다. RAG는 꺼져 있어 RAG 결과는 승인 조건에서 빠집니다.
 */
@IntegrationTest
@Transactional
class SecurityScanFlowTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val entityManager: EntityManager,
    @Autowired private val jenkins: FakeJenkinsClient,
    @Autowired private val store: FakeDeployManifestStore,
) {
    private var ownerId = 0L
    private var reviewerId = 0L
    private var projectId = 0L

    @BeforeEach
    fun setUp() {
        jenkins.reset()
        store.reset()
        store.enabled = true
        ownerId = insertMember("owner", "DEVELOPER")
        reviewerId = insertMember("reviewer", "REVIEWER")
        val templateId =
            queryForId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
        projectId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain, repo_url, develop_image_name)
                VALUES ('설비 점검', 'FE_BE', 'ETC', $ownerId, $templateId, 'facility', '$REPO', '$DEV_IMAGE')
                RETURNING app_id
                """.trimIndent(),
            )
        val path = "apps/facility-$projectId"
        store.files["$path/routing.yaml"] = "dev:\n  release: $DEV_RELEASE\n"
        store.files["$path/releases/$DEV_RELEASE/values.yaml"] = "release: $DEV_RELEASE\nnamespace: app-$projectId\nimage: $DEV_IMAGE\n"
        jenkins.putRun(
            "facility-$projectId",
            DEV_RELEASE,
            PipelineRun(PipelineStatus.SUCCEEDED, report = PipelineReport(commitSha = HEAD_SHA, imageName = DEV_IMAGE)),
        )
    }

    @AfterEach
    fun tearDown() {
        jenkins.reset()
        store.reset()
    }

    @Test
    fun `공개 요청을 저장하면 결과를 비운 채 공개할 버전의 커밋으로 보안 검사 Job을 실행하고 결과가 나올 때까지 승인하지 않는다`() {
        val publishRequestId = release()

        val (job, trigger) = jenkins.securityScans.single()
        assertEquals("gscode-security-scan", job)
        assertEquals(publishRequestId, trigger.publishRequestId)
        assertEquals(projectId, trigger.projectId)
        assertEquals(DEV_IMAGE, trigger.imageName)
        assertEquals("container", trigger.appKind)
        assertEquals("https://gitlab.example.com/$REPO.git", trigger.repoUrl)
        assertEquals(HEAD_SHA, trigger.gitRef)
        assertTrue(trigger.scanId.matches(Regex("[0-9a-f]{32}")))
        assertNull(trivyColumn(publishRequestId))

        detail(publishRequestId).andExpect {
            jsonPath("$.data.trivyResult") { value(null) }
            jsonPath("$.data.ragResult") { value(null) }
            jsonPath("$.data.approvalBlock") { value("TRIVY_RUNNING") }
        }
        approve(publishRequestId).andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-APR-03") }
        }
    }

    @Test
    fun `결과가 FAIL이면 목록과 상세에 결과를 보여 주고 승인하지 않으며 보완 요청은 받는다`() {
        val publishRequestId = release()
        val scanId =
            jenkins.securityScans
                .single()
                .second.scanId

        webhook(publishRequestId, scanId, "FAIL").andExpect { status { isNoContent() } }

        detail(publishRequestId).andExpect {
            jsonPath("$.data.trivyResult.status") { value("FAIL") }
            jsonPath("$.data.trivyResult.scanId") { value(scanId) }
            jsonPath("$.data.trivyResult.summary.HIGH") { value(1) }
            jsonPath("$.data.trivyResult.findings[0].id") { value("CVE-2026-0001") }
            jsonPath("$.data.trivyResult.findings[0].package") { value("example-lib") }
            jsonPath("$.data.trivyResult.findings[0].blocking") { value(true) }
            jsonPath("$.data.trivyResult.buildUrl") { value("https://jenkins.example.com/job/gscode-security-scan/3/") }
            jsonPath("$.data.approvalBlock") { value("TRIVY_FAIL") }
        }
        mockMvc.get("/api/v1/approvals") { auth(reviewerId, PlatformRole.REVIEWER) }.andExpect {
            jsonPath("$.data[0].trivyStatus") { value("FAIL") }
            jsonPath("$.data[0].ragStatus") { value(null) }
        }
        approve(publishRequestId).andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-APR-05") }
        }
        // 다시 검사해도 같은 결과라 다시 검사하지 않습니다.
        rescan(publishRequestId).andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-APR-04") }
        }
        detail(publishRequestId).andExpect { jsonPath("$.data.status") { value("PENDING") } }

        mockMvc
            .post("/api/v1/approvals/$publishRequestId/request-changes") {
                auth(reviewerId, PlatformRole.REVIEWER)
                contentType = MediaType.APPLICATION_JSON
                content = """{"reason": "실패 기준에 해당하는 의존성을 고칠 버전 이상으로 올려 주세요."}"""
            }.andExpect { status { isOk() } }
    }

    @Test
    fun `결과가 WARN이면 승인할 수 있다`() {
        val publishRequestId = release()
        val scanId =
            jenkins.securityScans
                .single()
                .second.scanId

        webhook(publishRequestId, scanId, "WARN").andExpect { status { isNoContent() } }

        detail(publishRequestId).andExpect {
            jsonPath("$.data.trivyResult.status") { value("WARN") }
            jsonPath("$.data.approvalBlock") { value(null) }
        }
        approve(publishRequestId).andExpect { status { isAccepted() } }
    }

    @Test
    fun `HOOK-05는 먼저 온 결과를 남기고 없는 요청과 늦게 온 결과도 204로 받으며 토큰과 본문을 확인한다`() {
        val publishRequestId = release()
        val scanId =
            jenkins.securityScans
                .single()
                .second.scanId

        webhook(publishRequestId, scanId, "PASS", token = null).andExpect {
            status { isUnauthorized() }
            jsonPath("$.error.code") { value("ERR-HOOK-01") }
        }
        webhook(publishRequestId, "NOT-A-SCAN-ID", "PASS").andExpect {
            status { isBadRequest() }
            jsonPath("$.error.fields[0].field") { value("scanId") }
        }
        webhook(publishRequestId, scanId, "RUNNING").andExpect { status { isBadRequest() } }

        webhook(publishRequestId, scanId, "WARN").andExpect { status { isNoContent() } }
        // 다른 검사 실행의 결과가 늦게 와도 먼저 온 결과가 남습니다.
        webhook(publishRequestId, OTHER_SCAN_ID, "ERROR").andExpect { status { isNoContent() } }
        webhook(999_999, scanId, "PASS").andExpect { status { isNoContent() } }

        entityManager.flush()
        assertEquals("WARN", trivyColumn(publishRequestId))
    }

    @Test
    fun `Job을 실행하지 못하면 요청은 그대로 두고 ERROR로 남기며 다시 검사해 결과를 받는다`() {
        jenkins.failOnSecurityScan = true
        val publishRequestId = release()

        detail(publishRequestId).andExpect {
            jsonPath("$.data.status") { value("PENDING") }
            jsonPath("$.data.trivyResult.status") { value("ERROR") }
            jsonPath("$.data.trivyResult.error") { value("보안 검사를 시작하지 못했습니다(Job 실행 실패).") }
            jsonPath("$.data.approvalBlock") { value("TRIVY_ERROR") }
        }
        approve(publishRequestId).andExpect { jsonPath("$.error.code") { value("ERR-APR-03") } }

        // 다시 검사하기는 승인자·관리자만 부릅니다.
        rescan(publishRequestId, asMember = ownerId, role = PlatformRole.DEVELOPER).andExpect { status { isForbidden() } }
        jenkins.failOnSecurityScan = false
        rescan(publishRequestId).andExpect {
            status { isAccepted() }
            jsonPath("$.data.publishRequestId") { value(publishRequestId) }
            jsonPath("$.data.trivyResult") { value(null) }
        }
        val first =
            jenkins.securityScans
                .single()
                .second.scanId
        detail(publishRequestId).andExpect { jsonPath("$.data.approvalBlock") { value("TRIVY_RUNNING") } }

        // 검사 중에도 다시 요청할 수 있고(결과가 오지 않는 경우), Job이 하나 더 돌며 먼저 온 결과가 남습니다.
        rescan(publishRequestId).andExpect { status { isAccepted() } }
        val second =
            jenkins.securityScans
                .last()
                .second.scanId
        assertNotEquals(first, second)
        webhook(publishRequestId, second, "PASS").andExpect { status { isNoContent() } }
        webhook(publishRequestId, first, "FAIL").andExpect { status { isNoContent() } }
        detail(publishRequestId).andExpect { jsonPath("$.data.trivyResult.status") { value("PASS") } }

        // 결과가 있으면 다시 검사하지 않습니다.
        rescan(publishRequestId).andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-APR-04") }
        }
        approve(publishRequestId).andExpect { status { isAccepted() } }
        rescan(publishRequestId).andExpect { jsonPath("$.error.code") { value("ERR-APR-01") } }
    }

    @Test
    fun `공개할 버전을 빌드한 커밋을 찾지 못하면 Job을 실행하지 않고 ERROR로 남긴다`() {
        jenkins.reset()

        val publishRequestId = release()

        assertTrue(jenkins.securityScans.isEmpty())
        detail(publishRequestId).andExpect {
            jsonPath("$.data.trivyResult.status") { value("ERROR") }
            jsonPath("$.data.trivyResult.error") { value("공개할 버전을 빌드한 커밋을 찾지 못해 검사를 시작하지 못했습니다.") }
        }
    }

    @Test
    fun `결과와 관계없이 보완 요청은 받는다`() {
        val publishRequestId = release()

        mockMvc
            .post("/api/v1/approvals/$publishRequestId/request-changes") {
                auth(reviewerId, PlatformRole.REVIEWER)
                contentType = MediaType.APPLICATION_JSON
                content = """{"reason": "취약점 검사 결과를 기다리지 않고 돌려보냅니다."}"""
            }.andExpect { status { isOk() } }
    }

    @Test
    fun `이 기능 전에 만든 심사 중 요청은 검사 중으로 보이고 다시 검사해 결과를 받은 뒤 승인한다`() {
        val publishRequestId =
            queryForId(
                """
                INSERT INTO publish_request (app_id, requester_id, image_name, change_log)
                VALUES ($projectId, $ownerId, '$DEV_IMAGE', '지난 공개 요청') RETURNING publish_request_id
                """.trimIndent(),
            )

        detail(publishRequestId).andExpect { jsonPath("$.data.approvalBlock") { value("TRIVY_RUNNING") } }
        rescan(publishRequestId).andExpect { status { isAccepted() } }
        val scanId =
            jenkins.securityScans
                .single()
                .second.scanId
        webhook(publishRequestId, scanId, "PASS").andExpect { status { isNoContent() } }

        approve(publishRequestId).andExpect { status { isAccepted() } }
    }

    @Test
    fun `요청자는 DB에 남은 공개 요청 보안 검사 결과를 빌드 주소 없이 보고, 관계없는 현업자는 볼 수 없다`() {
        val publishRequestId = release()
        val otherId = insertMember("other", "DEVELOPER")
        val adminId = insertMember("admin", "ADMIN")

        publishScan(publishRequestId, ownerId).andExpect {
            status { isOk() }
            jsonPath("$.data.publishRequestId") { value(publishRequestId) }
            jsonPath("$.data.projectId") { value(projectId) }
            jsonPath("$.data.requestStatus") { value("PENDING") }
            jsonPath("$.data.state") { value("RUNNING") }
            jsonPath("$.data.result") { value(null) }
        }

        val scanId =
            jenkins.securityScans
                .single()
                .second.scanId
        webhook(publishRequestId, scanId, "FAIL").andExpect { status { isNoContent() } }
        publishScan(publishRequestId, ownerId).andExpect {
            jsonPath("$.data.state") { value("DONE") }
            jsonPath("$.data.result.status") { value("FAIL") }
            jsonPath("$.data.result.summary.HIGH") { value(1) }
            jsonPath("$.data.result.findings[0].id") { value("CVE-2026-0001") }
            jsonPath("$.data.result.findings[0].package") { value("example-lib") }
            jsonPath("$.data.result.findings[0].blocking") { value(true) }
            jsonPath("$.data.result.buildUrl") { value(null) }
        }
        publishScan(publishRequestId, reviewerId, PlatformRole.REVIEWER).andExpect { status { isOk() } }
        publishScan(publishRequestId, adminId, PlatformRole.ADMIN).andExpect { status { isOk() } }
        publishScan(publishRequestId, otherId).andExpect {
            status { isForbidden() }
            jsonPath("$.error.code") { value("ERR-COMMON-03") }
        }
        publishScan(999_999, ownerId).andExpect {
            status { isNotFound() }
            jsonPath("$.error.code") { value("ERR-DEP-01") }
        }
    }

    @Test
    fun `AI 도구용 공개 요청 보안 검사 목록과 세부는 DB 결과를 나눠 주고 같은 권한으로 막는다`() {
        val publishRequestId = release()
        val otherId = insertMember("other", "DEVELOPER")
        publishFindings(publishRequestId, ownerId).andExpect {
            status { isOk() }
            jsonPath("$.data.requestStatus") { value("PENDING") }
            jsonPath("$.data.state") { value("RUNNING") }
            jsonPath("$.data.result") { value(null) }
        }

        val scanId =
            jenkins.securityScans
                .single()
                .second.scanId
        webhook(publishRequestId, scanId, "FAIL").andExpect { status { isNoContent() } }
        publishFindings(publishRequestId, ownerId).andExpect {
            status { isOk() }
            jsonPath("$.data.publishRequestId") { value(publishRequestId) }
            jsonPath("$.data.projectId") { value(projectId) }
            jsonPath("$.data.state") { value("DONE") }
            jsonPath("$.data.result.status") { value("FAIL") }
            jsonPath("$.data.result.summary.MEDIUM") { value(3) }
            jsonPath("$.data.result.blockingCount") { value(1) }
            jsonPath("$.data.result.items[0].id") { value("CVE-2026-0001") }
            jsonPath("$.data.result.items[0].package") { value("example-lib") }
            jsonPath("$.data.result.findings") { doesNotExist() }
        }
        publishFinding(publishRequestId, "CVE-2026-0001", reviewerId, PlatformRole.REVIEWER).andExpect {
            status { isOk() }
            jsonPath("$.data.finding.title") { value("취약점 제목") }
            jsonPath("$.data.finding.description") { value("취약점 설명") }
            jsonPath("$.data.finding.items[0].installedVersion") { value("1.2.0") }
            jsonPath("$.data.finding.items[0].fixedVersion") { value("1.2.1") }
        }
        publishFinding(publishRequestId, "CVE-2026-9999", ownerId).andExpect {
            status { isNotFound() }
            jsonPath("$.error.code") { value("ERR-DEP-20") }
        }
        publishFindings(publishRequestId, otherId).andExpect {
            status { isForbidden() }
            jsonPath("$.error.code") { value("ERR-COMMON-03") }
        }
        publishFinding(publishRequestId, "CVE-2026-0001", otherId).andExpect {
            status { isForbidden() }
            jsonPath("$.error.code") { value("ERR-COMMON-03") }
        }
        publishFindings(999_999, ownerId).andExpect {
            status { isNotFound() }
            jsonPath("$.error.code") { value("ERR-DEP-01") }
        }
    }

    @Test
    fun `결과 없이 끝난 공개 요청은 NOT_RUN이다`() {
        val publishRequestId = release()
        mockMvc.post("/api/v1/publish-requests/$publishRequestId/cancel") { auth(ownerId) }.andExpect { status { isOk() } }

        publishScan(publishRequestId, ownerId).andExpect {
            jsonPath("$.data.requestStatus") { value("CANCELED") }
            jsonPath("$.data.state") { value("NOT_RUN") }
            jsonPath("$.data.result") { value(null) }
        }
    }

    private fun release(): Long {
        mockMvc
            .post("/api/v1/projects/$projectId/deployments/release") {
                auth(ownerId)
                contentType = MediaType.APPLICATION_JSON
                content = """{"imageName": "$DEV_IMAGE", "changeLog": "점검 기록 추가", "accessScope": {"companyWide": true}}"""
            }.andExpect {
                status { isAccepted() }
                jsonPath("$.data.ragResult") { value(null) }
            }
        return queryForId("SELECT max(publish_request_id) FROM publish_request WHERE app_id = $projectId")
    }

    private fun publishScan(
        publishRequestId: Long,
        memberId: Long,
        role: PlatformRole = PlatformRole.DEVELOPER,
    ): ResultActionsDsl = mockMvc.get("/api/v1/publish-requests/$publishRequestId/security-scan") { auth(memberId, role) }

    private fun publishFindings(
        publishRequestId: Long,
        memberId: Long,
        role: PlatformRole = PlatformRole.DEVELOPER,
    ): ResultActionsDsl = mockMvc.get("/api/v1/publish-requests/$publishRequestId/security-scan/findings") { auth(memberId, role) }

    private fun publishFinding(
        publishRequestId: Long,
        vulnerabilityId: String,
        memberId: Long,
        role: PlatformRole = PlatformRole.DEVELOPER,
    ): ResultActionsDsl =
        mockMvc.get("/api/v1/publish-requests/$publishRequestId/security-scan/findings/$vulnerabilityId") { auth(memberId, role) }

    private fun detail(publishRequestId: Long): ResultActionsDsl =
        mockMvc.get("/api/v1/approvals/$publishRequestId") { auth(reviewerId, PlatformRole.REVIEWER) }

    private fun approve(publishRequestId: Long): ResultActionsDsl =
        mockMvc.post("/api/v1/approvals/$publishRequestId/approve") {
            auth(reviewerId, PlatformRole.REVIEWER)
            contentType = MediaType.APPLICATION_JSON
            content = "{}"
        }

    private fun rescan(
        publishRequestId: Long,
        asMember: Long = reviewerId,
        role: PlatformRole = PlatformRole.REVIEWER,
    ): ResultActionsDsl = mockMvc.post("/api/v1/approvals/$publishRequestId/security-scan") { auth(asMember, role) }

    private fun webhook(
        publishRequestId: Long,
        scanId: String,
        status: String,
        token: String? = VALID_TOKEN,
    ): ResultActionsDsl =
        mockMvc.put("/api/v1/webhooks/security-scans") {
            token?.let { header(WebhookTokenInterceptor.TOKEN_HEADER, it) }
            contentType = MediaType.APPLICATION_JSON
            content =
                """
                {
                  "publishRequestId": $publishRequestId,
                  "scanId": "$scanId",
                  "result": {
                    "status": "$status",
                    "scannedAt": "2026-11-04T15:00:00+09:00",
                    "trivyVersion": "0.58.0",
                    "dbUpdatedAt": "2026-11-04T06:00:00+09:00",
                    "summary": { "CRITICAL": 0, "HIGH": 1, "MEDIUM": 3, "LOW": 5, "UNKNOWN": 0 },
                    "findings": [
                      { "id": "CVE-2026-0001", "severity": "HIGH", "target": "frontend/package-lock.json",
                        "package": "example-lib", "installedVersion": "1.2.0", "fixedVersion": "1.2.1",
                        "title": "취약점 제목", "description": "취약점 설명", "blocking": true }
                    ],
                    "buildUrl": "https://jenkins.example.com/job/gscode-security-scan/3/",
                    "error": null
                  }
                }
                """.trimIndent()
        }

    private fun org.springframework.test.web.servlet.MockHttpServletRequestDsl.auth(
        memberId: Long,
        role: PlatformRole = PlatformRole.DEVELOPER,
    ) {
        header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId, setOf(role)))
    }

    private fun trivyColumn(publishRequestId: Long): String? =
        jdbcTemplate.queryForObject(
            "SELECT trivy_result->>'status' FROM publish_request WHERE publish_request_id = ?",
            String::class.java,
            publishRequestId,
        )

    private fun insertMember(
        name: String,
        role: String,
    ): Long =
        queryForId(
            """
            INSERT INTO member (name, sso_subject, email, status, role)
            VALUES ('$name', 'sso-$name', '$name@example.com', 'ACTIVE', '$role') RETURNING member_id
            """.trimIndent(),
        )

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))

    private companion object {
        const val VALID_TOKEN = "test-webhook-token"
        const val REPO = "gscode-apps/facility"
        const val DEV_RELEASE = "1-0123456789abcdef0123456789abcdef"
        const val DEV_IMAGE = "registry/facility@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        const val HEAD_SHA = "head000000000000000000000000000000000000"
        const val OTHER_SCAN_ID = "ffffffffffffffffffffffffffffffff"
    }
}
