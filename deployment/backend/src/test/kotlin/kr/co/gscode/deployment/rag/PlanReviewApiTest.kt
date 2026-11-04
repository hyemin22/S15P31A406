package kr.co.gscode.deployment.rag

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.gitlab.FakeGitLabClient
import kr.co.gscode.rag.document.GovernanceDocumentLoader
import kr.co.gscode.rag.ingest.GovernanceIngestor
import kr.co.gscode.rag.review.Concern
import kr.co.gscode.rag.review.Judgment
import kr.co.gscode.rag.review.PlanFeature
import kr.co.gscode.rag.review.SecurityTopic
import kr.co.gscode.rag.review.Verdict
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
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.json.JsonMapper
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** RAG-01·05·06과 PROJ-04의 보안 검토 확인 통합 테스트입니다(ADR 0044). 임베딩과 판정 LLM은 가짜를 씁니다. */
@IntegrationTest
@Transactional
class PlanReviewApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val llm: FakePlanSecurityLlm,
    @Autowired private val gitLab: FakeGitLabClient,
    @Autowired private val ingestor: GovernanceIngestor,
    @Autowired private val json: JsonMapper,
) {
    private var memberId = 0L
    private var otherId = 0L
    private var adminId = 0L
    private var templateId = 0L

    private val exportFeature =
        PlanFeature("export", "고객 명단 내려받기", listOf(Concern(SecurityTopic.DOWNLOAD_EXPORT, "고객 명단을 엑셀 파일로 내려받는다")))
    private val chartFeature = PlanFeature("chart", "판매 차트", emptyList())

    @BeforeEach
    fun setUp() {
        memberId = insertMember("planner", "DEVELOPER")
        otherId = insertMember("other", "DEVELOPER")
        adminId = insertMember("admin", "ADMIN")
        templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('frontend', 'test/frontend') RETURNING template_id")
        gitLab.reset()
        gitLab.addProject("test/frontend")
        llm.reset()
    }

    @AfterEach
    fun tearDown() = llm.reset()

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
    fun `LLM이 연결되지 않으면 기획서 전체를 확인 필요로 저장하고 원문은 저장하지 않는다`() {
        review(memberId).andExpect {
            status { isCreated() }
            header { exists("Location") }
            jsonPath("$.data.result") { value("NEEDS_REVIEW") }
            jsonPath("$.data.pass") { value(false) }
            jsonPath("$.data.llmAvailable") { value(false) }
            jsonPath("$.data.items.length()") { value(1) }
            jsonPath("$.data.items[0].featureId") { value("plan") }
            jsonPath("$.data.documentVersions.personal-information-protection-act") { isString() }
        }

        val row =
            jdbcTemplate.queryForMap(
                "SELECT member_id, detail ->> 'planHash' AS plan_hash, result::text AS result, app_id FROM plan_review",
            )
        assertEquals(memberId, row["member_id"])
        assertEquals(64, (row["plan_hash"] as String).length)
        assertEquals(null, row["app_id"])
        val stored = jdbcTemplate.queryForObject("SELECT detail::text FROM plan_review", String::class.java)
        assertTrue(!checkNotNull(stored).contains(PLAN_MARKER), "PLAN.md 원문이 저장되면 안 됩니다.")
    }

    @Test
    fun `기능별로 검색한 정책 조각을 판정 LLM에 넘기고 근거를 든 FAIL을 돌려준다`() {
        llm.features = listOf(chartFeature, exportFeature)
        llm.judge = { evidence ->
            evidence.map {
                Judgment(
                    it.feature.featureId,
                    Verdict.FAIL,
                    "명단 전체를 내려받습니다.",
                    "필요한 열만 내려받게 합니다.",
                    listOf(it.chunks.first().chunkId),
                )
            }
        }

        review(memberId).andExpect {
            status { isCreated() }
            jsonPath("$.data.result") { value("FAIL") }
            jsonPath("$.data.llmAvailable") { value(true) }
            jsonPath("$.data.items[0].featureId") { value("chart") }
            jsonPath("$.data.items[0].verdict") { value("PASS") }
            jsonPath("$.data.items[1].verdict") { value("FAIL") }
            jsonPath("$.data.items[1].suggestion") { value("필요한 열만 내려받게 합니다.") }
            jsonPath("$.data.items[1].citations[0].documentTitle") { isString() }
            jsonPath("$.data.items[1].citations[0].source") { isString() }
        }
    }

    @Test
    fun `요청 값을 검증한다`() {
        review(memberId, projectType = "mobile").andExpect { status { isBadRequest() } }
        review(memberId, plan = "").andExpect { status { isBadRequest() } }
        review(memberId, plan = "가".repeat(22_000)).andExpect {
            status { isBadRequest() }
            jsonPath("$.error.fields[0].field") { value("planMarkdown") }
        }
    }

    @Test
    fun `검토 결과는 요청자와 관리자만 본다`() {
        val reviewId = reviewId(memberId)

        get(reviewId, memberId).andExpect {
            status { isOk() }
            jsonPath("$.data.reviewId") { value(reviewId) }
        }
        get(reviewId, adminId, setOf(PlatformRole.ADMIN)).andExpect { status { isOk() } }
        get(reviewId, otherId).andExpect {
            status { isNotFound() }
            jsonPath("$.error.code") { value("ERR-RAG-04") }
        }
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
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId))
                contentType = MediaType.APPLICATION_JSON
                content = search
            }.andExpect { status { isForbidden() } }
    }

    @Test
    fun `FAIL 검토로는 프로젝트를 등록하지 못한다`() {
        llm.features = listOf(exportFeature)
        llm.judge =
            { evidence -> evidence.map { Judgment(it.feature.featureId, Verdict.FAIL, "위반", null, listOf(it.chunks.first().chunkId)) } }
        val reviewId = reviewId(memberId)

        createProject(reviewId).andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-RAG-05") }
        }
        assertEquals(0L, jdbcTemplate.queryForObject("SELECT count(*) FROM app", Long::class.java))
    }

    @Test
    fun `FAIL이 아닌 본인 검토는 한 번만 등록에 쓴다`() {
        val reviewId = reviewId(memberId)

        createProject(reviewId, asMember = otherId).andExpect { jsonPath("$.error.code") { value("ERR-RAG-04") } }
        createProject(reviewId).andExpect { status { isCreated() } }
        val appId = jdbcTemplate.queryForObject("SELECT app_id FROM app WHERE domain = 'plan-app'", Long::class.java)
        assertEquals(
            appId,
            jdbcTemplate.queryForObject("SELECT app_id FROM plan_review WHERE plan_review_id = ?", Long::class.java, reviewId),
        )
        createProject(reviewId, domain = "plan-app-2", name = "두 번째 앱").andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-RAG-06") }
        }
    }

    @Test
    fun `검토를 필수로 켜지 않았으면 검토 없이도 등록한다`() {
        createProject(null).andExpect { status { isCreated() } }
    }

    private fun review(
        asMember: Long,
        plan: String = "# 기획서\n$PLAN_MARKER 고객 명단을 엑셀로 내려받는 대시보드",
        projectType: String = "frontend",
    ): ResultActionsDsl =
        mockMvc.post("/api/v1/rag/plan-reviews") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(asMember))
            contentType = MediaType.APPLICATION_JSON
            content = json.writeValueAsString(mapOf("planMarkdown" to plan, "projectType" to projectType))
        }

    private fun reviewId(asMember: Long): Long {
        val body = review(asMember).andReturn().response.contentAsString
        return json
            .readTree(body)
            .path("data")
            .path("reviewId")
            .asLong()
    }

    private fun get(
        reviewId: Long,
        asMember: Long,
        roles: Set<PlatformRole> = setOf(PlatformRole.DEVELOPER),
    ): ResultActionsDsl =
        mockMvc.get("/api/v1/rag/plan-reviews/$reviewId") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(asMember, roles)) }

    private fun createProject(
        planReviewId: Long?,
        asMember: Long = memberId,
        domain: String = "plan-app",
        name: String = "기획 검토 앱",
    ): ResultActionsDsl =
        mockMvc.post("/api/v1/projects") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(asMember))
            contentType = MediaType.APPLICATION_JSON
            content =
                json.writeValueAsString(
                    mapOf(
                        "name" to name,
                        "domain" to domain,
                        "category" to "DASHBOARD",
                        "templateId" to templateId,
                        "planReviewId" to planReviewId,
                    ),
                )
        }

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
        const val PLAN_MARKER = "원문-표식-7f3a"
    }
}
