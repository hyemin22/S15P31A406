package kr.co.gscode.deployment.rag

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.gitlab.FakeGitLabClient
import kr.co.gscode.deployment.jenkins.FakeJenkinsClient
import kr.co.gscode.deployment.jenkins.PipelineReport
import kr.co.gscode.deployment.jenkins.PipelineRun
import kr.co.gscode.deployment.jenkins.PipelineStatus
import kr.co.gscode.deployment.manifest.FakeDeployManifestStore
import kr.co.gscode.deployment.securityscan.SecurityScanTestData
import kr.co.gscode.rag.document.GovernanceDocumentLoader
import kr.co.gscode.rag.ingest.GovernanceIngestor
import kr.co.gscode.rag.review.Concern
import kr.co.gscode.rag.review.FeatureEvidence
import kr.co.gscode.rag.review.Judgment
import kr.co.gscode.rag.review.PlanFeature
import kr.co.gscode.rag.review.SecurityTopic
import kr.co.gscode.rag.review.Verdict
import org.hamcrest.Matchers.containsString
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.json.JsonMapper
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 공개 요청(DEP-02)의 보안 검사와 관리자 검색(RAG-01) 통합 테스트입니다(ADR 0044). 이 테스트만 RAG를 켭니다.
 * 임베딩과 판정 LLM, GitLab·Jenkins·배포 정의 저장소는 가짜를 씁니다.
 */
@IntegrationTest
@Transactional
@TestPropertySource(properties = ["gscode.rag.enabled=true"])
class PublishSecurityCheckApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val llm: FakePlanSecurityLlm,
    @Autowired private val gitLab: FakeGitLabClient,
    @Autowired private val jenkins: FakeJenkinsClient,
    @Autowired private val store: FakeDeployManifestStore,
    @Autowired private val ingestor: GovernanceIngestor,
    @Autowired private val json: JsonMapper,
) {
    private var ownerId = 0L
    private var adminId = 0L
    private var projectId = 0L

    private val exportFeature =
        PlanFeature("export", "고객 명단 내려받기", listOf(Concern(SecurityTopic.DOWNLOAD_EXPORT, "고객 명단을 엑셀 파일로 내려받는다")))
    private val chartFeature = PlanFeature("chart", "판매 차트", emptyList())

    @BeforeEach
    fun setUp() {
        gitLab.reset()
        jenkins.reset()
        store.reset()
        llm.reset()
        store.enabled = true
        gitLab.addProject(REPO)
        ownerId = insertMember("owner", "DEVELOPER")
        adminId = insertMember("admin", "ADMIN")
        val templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('frontend', 'templates/frontend') RETURNING template_id")
        projectId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain, repo_url, develop_image_name)
                VALUES ('고객 대시보드', 'STATIC_WEBSITE', 'DASHBOARD', $ownerId, $templateId, 'customer', '$REPO', '$DEV_IMAGE')
                RETURNING app_id
                """.trimIndent(),
            )
        val path = "apps/customer-$projectId"
        store.files["$path/routing.yaml"] = "dev:\n  release: $DEV_RELEASE\n"
        store.files["$path/releases/$DEV_RELEASE/values.yaml"] = "release: $DEV_RELEASE\nnamespace: app-$projectId\nimage: $DEV_IMAGE\n"
        jenkins.putRun(
            "customer-$projectId",
            DEV_RELEASE,
            PipelineRun(PipelineStatus.SUCCEEDED, report = PipelineReport(commitSha = HEAD_SHA, imageName = DEV_IMAGE)),
        )
        gitLab.putFile(REPO, "PLAN.md", "# 고객 대시보드\n고객 명단을 엑셀로 내려받는다")
    }

    @AfterEach
    fun tearDown() {
        llm.reset()
        store.reset()
        gitLab.reset()
        jenkins.reset()
    }

    @Test
    fun `기동할 때 리소스의 정책 문서를 모두 넣었고 다시 맞춰도 바뀐 문서가 없다`() {
        val documents = GovernanceDocumentLoader.load()
        val stored = jdbcTemplate.queryForList("SELECT DISTINCT metadata->>'documentId' FROM rag_chunk ORDER BY 1", String::class.java)

        assertEquals(documents.map { it.id }, stored)
        assertEquals(
            documents.sumOf { it.chunks.size }.toLong(),
            jdbcTemplate.queryForObject("SELECT count(*) FROM rag_chunk", Long::class.java),
        )
        assertTrue(ingestor.ingest(documents).updated.isEmpty())
    }

    @Test
    fun `근거를 든 FAIL이어도 공개 요청을 저장하고 결과를 남겨 승인자가 볼 기능을 돌려준다`() {
        var judged: List<FeatureEvidence> = emptyList()
        llm.features = listOf(chartFeature, exportFeature)
        llm.judge = { evidence ->
            judged = evidence
            evidence.map {
                Judgment(it.feature.featureId, Verdict.FAIL, "명단 전체를 내려받습니다.", "필요한 열만 내려받게 합니다.", listOf(it.chunks.first().chunkId))
            }
        }

        release().andExpect {
            status { isAccepted() }
            jsonPath("$.data.ragResult.status") { value("FAIL") }
            jsonPath("$.data.ragResult.failedFeatures.length()") { value(1) }
            jsonPath("$.data.ragResult.failedFeatures[0].name") { value("고객 명단 내려받기") }
            jsonPath("$.data.ragResult.failedFeatures[0].description") { value("명단 전체를 내려받습니다.") }
            jsonPath("$.data.ragResult.failedFeatures[0].suggestion") { value("필요한 열만 내려받게 합니다.") }
            jsonPath("$.data.ragResult.failedFeatures[0].citations[0]") { value(containsString(" - ")) }
        }

        assertEquals(listOf("export"), judged.map { it.feature.featureId })
        assertEquals(1L, publishRequests())
        val stored = json.readTree(jdbcTemplate.queryForObject("SELECT rag_result::text FROM publish_request", String::class.java))
        assertEquals("FAIL", stored["status"].asString())
        assertEquals(HEAD_SHA, stored["commitSha"].asString())
        assertEquals(
            listOf("PASS", "FAIL"),
            stored["features"]
                .iterator()
                .asSequence()
                .map { it["verdict"].asString() }
                .toList(),
        )
        assertTrue(stored["checkedAt"].isString)
        // RAG가 PLAN.md를 읽은 커밋으로 Trivy 보안 검사 Job을 실행합니다.
        val (job, trigger) = jenkins.securityScans.single()
        assertEquals("gscode-security-scan", job)
        assertEquals(HEAD_SHA, trigger.gitRef)
        assertEquals("static", trigger.appKind)
        assertEquals(DEV_IMAGE, trigger.imageName)
        assertEquals("https://gitlab.example.com/$REPO.git", trigger.repoUrl)
        assertTrue(trigger.scanId.matches(Regex("[0-9a-f]{32}")))
    }

    @Test
    fun `PASS면 공개 요청과 결과를 저장한다`() {
        llm.features = listOf(chartFeature, exportFeature)
        llm.judge = { evidence -> evidence.map { Judgment(it.feature.featureId, Verdict.PASS, "필요한 열만 내려받습니다.", null, emptyList()) } }

        release().andExpect {
            status { isAccepted() }
            jsonPath("$.data.ragResult.status") { value("PASS") }
            jsonPath("$.data.ragResult.failedFeatures.length()") { value(0) }
        }

        assertEquals(1L, publishRequests())
        assertEquals("PASS", jdbcTemplate.queryForObject("SELECT rag_result->>'status' FROM publish_request", String::class.java))
    }

    @Test
    fun `RAG가 켜져 있으면 RAG 결과가 없는 요청은 승인하지 않고 다시 검사하면 기획서를 판정해 남긴다`() {
        val reviewerId = insertMember("reviewer", "REVIEWER")
        // ADR 0047 전이나 RAG를 켜기 전의 요청입니다. Trivy 결과는 이미 있습니다.
        val publishRequestId =
            queryForId(
                """
                INSERT INTO publish_request (app_id, requester_id, image_name, change_log, trivy_result)
                VALUES ($projectId, $ownerId, '$DEV_IMAGE', '첫 공개', '${SecurityScanTestData.PASS_JSON}') RETURNING publish_request_id
                """.trimIndent(),
            )
        llm.features = listOf(exportFeature)
        llm.judge = { evidence ->
            evidence.map { Judgment(it.feature.featureId, Verdict.FAIL, "명단 전체를 내려받습니다.", null, listOf(it.chunks.first().chunkId)) }
        }

        reviewerGet("/api/v1/approvals/$publishRequestId", reviewerId).andExpect {
            jsonPath("$.data.approvalBlock") { value("RAG_MISSING") }
            jsonPath("$.data.ragResult") { value(null) }
        }
        reviewerPost("/api/v1/approvals/$publishRequestId/approve", reviewerId).andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-APR-03") }
        }

        reviewerPost("/api/v1/approvals/$publishRequestId/security-scan", reviewerId).andExpect {
            status { isAccepted() }
            jsonPath("$.data.ragResult.status") { value("FAIL") }
            jsonPath("$.data.trivyResult.status") { value("PASS") }
        }
        // Trivy 결과는 그대로 두고 Job을 다시 실행하지 않습니다.
        assertTrue(jenkins.securityScans.isEmpty())
        reviewerGet("/api/v1/approvals/$publishRequestId", reviewerId).andExpect {
            jsonPath("$.data.approvalBlock") { value(null) }
            jsonPath("$.data.ragResult.features[0].verdict") { value("FAIL") }
        }
        reviewerPost("/api/v1/approvals/$publishRequestId/security-scan", reviewerId).andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-APR-04") }
        }
        // RAG FAIL이어도 결과가 있으면 승인할 수 있습니다(승인자 판단).
        reviewerPost("/api/v1/approvals/$publishRequestId/approve", reviewerId).andExpect { status { isAccepted() } }
    }

    @Test
    fun `RAG 결과가 없고 Trivy가 FAIL이면 빠진 결과를 먼저 알리고 다시 검사한 뒤에도 승인하지 않는다`() {
        val reviewerId = insertMember("reviewer", "REVIEWER")
        val publishRequestId =
            queryForId(
                """
                INSERT INTO publish_request (app_id, requester_id, image_name, change_log, trivy_result)
                VALUES ($projectId, $ownerId, '$DEV_IMAGE', '첫 공개', '${SecurityScanTestData.FAIL_JSON}') RETURNING publish_request_id
                """.trimIndent(),
            )
        llm.features = listOf(chartFeature)
        llm.judge = { evidence -> evidence.map { Judgment(it.feature.featureId, Verdict.PASS, "합계만 보여 줍니다.", null, emptyList()) } }

        reviewerGet("/api/v1/approvals/$publishRequestId", reviewerId).andExpect {
            jsonPath("$.data.approvalBlock") { value("RAG_MISSING") }
        }
        reviewerPost("/api/v1/approvals/$publishRequestId/security-scan", reviewerId).andExpect {
            status { isAccepted() }
            jsonPath("$.data.ragResult.status") { value("PASS") }
            jsonPath("$.data.trivyResult.status") { value("FAIL") }
        }
        // Trivy 결과는 그대로 두고 Job을 다시 실행하지 않습니다.
        assertTrue(jenkins.securityScans.isEmpty())
        reviewerGet("/api/v1/approvals/$publishRequestId", reviewerId).andExpect {
            jsonPath("$.data.approvalBlock") { value("TRIVY_FAIL") }
        }
        reviewerPost("/api/v1/approvals/$publishRequestId/approve", reviewerId).andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-APR-05") }
        }
    }

    @Test
    fun `근거 없는 FAIL은 PASS로 낮춰 공개 요청을 받는다`() {
        llm.features = listOf(exportFeature)
        llm.judge = { evidence -> evidence.map { Judgment(it.feature.featureId, Verdict.FAIL, "위반", null, listOf(999_999)) } }

        release().andExpect { status { isAccepted() } }
    }

    @Test
    fun `판정 LLM이 연결되지 않으면 503으로 거절하고 공개 요청을 저장하지 않는다`() {
        release().andExpect {
            status { isServiceUnavailable() }
            jsonPath("$.error.code") { value("ERR-RAG-06") }
        }

        assertEquals(0L, publishRequests())
        assertTrue(jenkins.securityScans.isEmpty())
    }

    @Test
    fun `공개할 버전에 PLAN_md가 없거나 너무 크면 검사하지 않고 거절한다`() {
        llm.features = listOf(chartFeature)
        gitLab.files.clear()
        release().andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-RAG-04") }
        }

        gitLab.putFile(REPO, "PLAN.md", "가".repeat(22_000))
        release().andExpect {
            status { isBadRequest() }
            jsonPath("$.error.fields[0].field") { value("PLAN.md") }
        }
        assertEquals(0L, publishRequests())
    }

    @Test
    fun `공개할 이미지를 빌드한 커밋을 찾지 못하면 ERR-DEP-11이다`() {
        llm.features = listOf(chartFeature)
        jenkins.reset()

        release().andExpect {
            status { isNotFound() }
            jsonPath("$.error.code") { value("ERR-DEP-11") }
        }
    }

    @Test
    fun `공개 요청 규칙에 어긋나는 요청은 검사하지 않고 공개 요청 검증이 거절한다`() {
        // LLM이 연결되지 않았으므로 검사했다면 503입니다.
        release(imageName = "registry/customer@sha256:${"b".repeat(64)}").andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-DEP-09") }
        }
        release(asMember = adminId, roles = setOf(PlatformRole.ADMIN)).andExpect { status { isForbidden() } }
    }

    @Test
    fun `관리자 검색은 임계값과 상관없이 유사도 순으로 돌려주고 관리자만 부른다`() {
        val search = """{"query": "개인정보를 엑셀로 내려받기", "limit": 3}"""
        mockMvc
            .post("/api/v1/admin/rag/search") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(adminId, setOf(PlatformRole.ADMIN)))
                contentType = MediaType.APPLICATION_JSON
                content = search
            }.andExpect {
                status { isOk() }
                jsonPath("$.data.threshold") { value(0.1) }
                jsonPath("$.data.hits.length()") { value(3) }
                jsonPath("$.data.hits[0].score") { isNumber() }
            }
        mockMvc
            .post("/api/v1/admin/rag/search") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId))
                contentType = MediaType.APPLICATION_JSON
                content = search
            }.andExpect { status { isForbidden() } }
    }

    private fun release(
        asMember: Long = ownerId,
        roles: Set<PlatformRole> = setOf(PlatformRole.DEVELOPER),
        imageName: String = DEV_IMAGE,
    ): ResultActionsDsl =
        mockMvc.post("/api/v1/projects/$projectId/deployments/release") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(asMember, roles))
            contentType = MediaType.APPLICATION_JSON
            content =
                json.writeValueAsString(
                    mapOf(
                        "imageName" to imageName,
                        "changeLog" to "고객 명단 내려받기 추가",
                        "accessScope" to mapOf("companyWide" to true),
                    ),
                )
        }

    private fun reviewerGet(
        path: String,
        reviewerId: Long,
    ): ResultActionsDsl =
        mockMvc.get(path) {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(reviewerId, setOf(PlatformRole.REVIEWER)))
        }

    private fun reviewerPost(
        path: String,
        reviewerId: Long,
    ): ResultActionsDsl =
        mockMvc.post(path) {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(reviewerId, setOf(PlatformRole.REVIEWER)))
        }

    private fun publishRequests(): Long =
        checkNotNull(jdbcTemplate.queryForObject("SELECT count(*) FROM publish_request", Long::class.java))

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
        const val REPO = "gscode-apps/customer"
        const val DEV_RELEASE = "1-0123456789abcdef0123456789abcdef"
        const val DEV_IMAGE = "registry/customer@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        const val HEAD_SHA = "head000000000000000000000000000000000000"
    }
}
