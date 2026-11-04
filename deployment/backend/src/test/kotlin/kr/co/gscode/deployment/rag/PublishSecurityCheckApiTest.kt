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
import kr.co.gscode.rag.document.GovernanceDocumentLoader
import kr.co.gscode.rag.ingest.GovernanceIngestor
import kr.co.gscode.rag.review.Concern
import kr.co.gscode.rag.review.DraftOpinion
import kr.co.gscode.rag.review.FeatureEvidence
import kr.co.gscode.rag.review.Judgment
import kr.co.gscode.rag.review.PlanFeature
import kr.co.gscode.rag.review.SecurityTopic
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.nullValue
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
 * 공개 요청(DEP-02)의 거버넌스 RAG 보안 검사와 관리자 검색(RAG-01) 통합 테스트입니다(ADR 0044·0047). 이 테스트만 RAG를 켭니다.
 * 검사는 요청을 저장하기 전에 끝나고, FAIL이어도 요청을 저장해 결과를 `publish_request.rag_result`에 남깁니다.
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
    fun `근거를 든 의견이 있으면 FAIL이어도 공개 요청을 저장하고, 결과를 응답과 공개 요청 상세와 승인 상세에서 보여 준다`() {
        var judged: List<FeatureEvidence> = emptyList()
        llm.features = listOf(chartFeature, exportFeature)
        llm.judge = { evidence ->
            judged = evidence
            evidence.map {
                Judgment(
                    it.feature.featureId,
                    DraftOpinion("명단 전체를 내려받습니다.", "필요한 열만 내려받게 합니다.", listOf(it.chunks.first().chunkId)),
                )
            }
        }

        val publishRequestId =
            release(
                "$.data.ragResult.status" to "FAIL",
                "$.data.ragResult.commitSha" to HEAD_SHA,
                "$.data.ragResult.features[1].verdict" to "FAIL",
            )

        assertEquals(listOf("export"), judged.map { it.feature.featureId })
        getPublishRequest(publishRequestId).andExpect {
            status { isOk() }
            jsonPath("$.data.status") { value("PENDING") }
            jsonPath("$.data.ragResult.status") { value("FAIL") }
            jsonPath("$.data.ragResult.checkedAt") { exists() }
            jsonPath("$.data.ragResult.features.length()") { value(2) }
            jsonPath("$.data.ragResult.features[0].name") { value("판매 차트") }
            jsonPath("$.data.ragResult.features[0].verdict") { value("PASS") }
            jsonPath("$.data.ragResult.features[0].description") { value(nullValue()) }
            jsonPath("$.data.ragResult.features[1].name") { value("고객 명단 내려받기") }
            jsonPath("$.data.ragResult.features[1].description") { value("명단 전체를 내려받습니다.") }
            jsonPath("$.data.ragResult.features[1].suggestion") { value("필요한 열만 내려받게 합니다.") }
            jsonPath("$.data.ragResult.features[1].citations[0]") { value(containsString(" - ")) }
        }
        mockMvc
            .get("/api/v1/approvals/$publishRequestId") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(adminId, setOf(PlatformRole.ADMIN)))
            }.andExpect {
                status { isOk() }
                jsonPath("$.data.ragResult.status") { value("FAIL") }
                jsonPath("$.data.ragResult.features[1].description") { value("명단 전체를 내려받습니다.") }
            }
    }

    @Test
    fun `의견이 없으면 PASS로 저장한다`() {
        llm.features = listOf(chartFeature, exportFeature)
        llm.judge = { evidence -> evidence.map { Judgment(it.feature.featureId, null) } }

        val publishRequestId = release("$.data.ragResult.status" to "PASS")

        assertEquals(
            "PASS",
            jdbcTemplate.queryForObject(
                "SELECT rag_result->>'status' FROM publish_request WHERE publish_request_id = ?",
                String::class.java,
                publishRequestId,
            ),
        )
    }

    @Test
    fun `근거 없는 의견은 버려 PASS로 저장한다`() {
        llm.features = listOf(exportFeature)
        llm.judge = { evidence -> evidence.map { Judgment(it.feature.featureId, DraftOpinion("위반", null, listOf(999_999))) } }

        release("$.data.ragResult.status" to "PASS", "$.data.ragResult.features[0].verdict" to "PASS")
    }

    @Test
    fun `판정 LLM이 연결되지 않으면 503으로 거절하고 공개 요청을 저장하지 않는다`() {
        releaseRequest().andExpect {
            status { isServiceUnavailable() }
            jsonPath("$.error.code") { value("ERR-RAG-06") }
        }

        assertEquals(0L, publishRequests())
    }

    @Test
    fun `공개할 버전에 PLAN_md가 없거나 너무 크면 검사하지 않고 거절한다`() {
        llm.features = listOf(chartFeature)
        gitLab.files.clear()
        releaseRequest().andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-RAG-04") }
        }

        gitLab.putFile(REPO, "PLAN.md", "가".repeat(22_000))
        releaseRequest().andExpect {
            status { isBadRequest() }
            jsonPath("$.error.fields[0].field") { value("PLAN.md") }
        }
        assertEquals(0L, publishRequests())
    }

    @Test
    fun `공개할 이미지를 빌드한 커밋을 찾지 못하면 ERR-DEP-11이다`() {
        llm.features = listOf(chartFeature)
        jenkins.reset()

        releaseRequest().andExpect {
            status { isNotFound() }
            jsonPath("$.error.code") { value("ERR-DEP-11") }
        }
    }

    @Test
    fun `공개 요청 규칙에 어긋나는 요청은 검사하지 않고 공개 요청 검증이 거절한다`() {
        // LLM이 연결되지 않았으므로 검사했다면 503입니다.
        releaseRequest(imageName = "registry/customer@sha256:${"b".repeat(64)}").andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-DEP-09") }
        }
        releaseRequest(asMember = adminId, roles = setOf(PlatformRole.ADMIN)).andExpect { status { isForbidden() } }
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

    /** 공개 요청을 보내 202와 [expected] 값을 확인하고 요청 ID를 돌려줍니다. */
    private fun release(vararg expected: Pair<String, String>): Long {
        val body =
            releaseRequest()
                .andExpect {
                    status { isAccepted() }
                    expected.forEach { (path, expectedValue) -> jsonPath(path) { value(expectedValue) } }
                }.andReturn()
                .response.contentAsString
        return json
            .readTree(body)
            .path("data")
            .path("publishRequestId")
            .asLong()
    }

    private fun releaseRequest(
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

    private fun getPublishRequest(publishRequestId: Long): ResultActionsDsl =
        mockMvc.get("/api/v1/publish-requests/$publishRequestId") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId))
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
