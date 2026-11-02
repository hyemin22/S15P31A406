package kr.co.gscode.deployment.publish

import jakarta.persistence.EntityManager
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.gitlab.FakeGitLabClient
import kr.co.gscode.deployment.gitlab.FakeGitLabClient.Comparison
import kr.co.gscode.deployment.gitlab.GitLabCommit
import kr.co.gscode.deployment.jenkins.FakeJenkinsClient
import kr.co.gscode.deployment.jenkins.PipelineReport
import kr.co.gscode.deployment.jenkins.PipelineRun
import kr.co.gscode.deployment.jenkins.PipelineStatus
import kr.co.gscode.deployment.manifest.FakeDeployManifestStore
import org.hamcrest.Matchers.contains
import org.hamcrest.Matchers.hasSize
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MockMvcResultMatchersDsl
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.transaction.annotation.Transactional
import java.time.OffsetDateTime

/**
 * DEP-15 공개 요청 변경 커밋 통합 테스트입니다. 이미지 → release(배포 정의 저장소) → 빌드한 커밋(Jenkins 빌드 결과) → GitLab 비교 순서로 찾습니다.
 * GitLab, Jenkins, 배포 정의 저장소는 가짜로 바꿉니다.
 */
@IntegrationTest
@Transactional
class ReleaseCommitApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val gitLab: FakeGitLabClient,
    @Autowired private val jenkins: FakeJenkinsClient,
    @Autowired private val store: FakeDeployManifestStore,
    @Autowired private val entityManager: EntityManager,
) {
    private var ownerId = 0L
    private var otherId = 0L
    private var adminId = 0L
    private var projectId = 0L
    private var templateProjectId = 0L

    private val appJob: String
        get() = "oil-stock-$projectId"

    @BeforeEach
    fun setUp() {
        gitLab.reset()
        jenkins.reset()
        store.reset()
        store.enabled = true
        gitLab.addProject(REPO)
        templateProjectId = gitLab.addProject("templates/frontend").id
        ownerId = insertMember("owner", "DEVELOPER")
        otherId = insertMember("other", "DEVELOPER")
        adminId = insertMember("admin", "ADMIN")
        val templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('frontend', 'templates/frontend') RETURNING template_id")
        projectId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain, repo_url, develop_image_name, deploy_image_name)
                VALUES ('유류 재고 대시보드', 'FE_ONLY', 'DASHBOARD', $ownerId, $templateId, 'oil-stock', '$REPO', '$DEV_IMAGE', '$PROD_IMAGE')
                RETURNING app_id
                """.trimIndent(),
            )
        deployed(dev = DEV_RELEASE to DEV_IMAGE, prod = PROD_RELEASE to PROD_IMAGE)
        built(DEV_RELEASE, DEV_IMAGE, HEAD_SHA)
        built(PROD_RELEASE, PROD_IMAGE, BASE_SHA)
    }

    @AfterEach
    fun tearDown() {
        store.reset()
        gitLab.reset()
        jenkins.reset()
    }

    @Test
    fun `이전 공개 버전의 커밋부터 확인용 버전의 커밋까지, 머지 커밋을 빼고 최근 것부터 준다`() {
        gitLab.comparisons[Comparison(REPO, BASE_SHA, HEAD_SHA)] =
            listOf(
                commit("c1", "지역 필터 추가", "2026-10-20T10:00:00+09:00"),
                commit("m1", "Merge branch 'feature'", "2026-10-21T10:00:00+09:00", parents = listOf("c1", "f1")),
                commit("c2", "기간 필터 추가", "2026-10-22T10:00:00+09:00"),
            )

        commits(ownerId).andExpect {
            status { isOk() }
            jsonPath("$.data.projectId") { value(projectId) }
            jsonPath("$.data.imageName") { value(DEV_IMAGE) }
            jsonPath("$.data.previousImageName") { value(PROD_IMAGE) }
            jsonPath("$.data.firstRelease") { value(false) }
            jsonPath("$.data.commits[*].title") { value(contains("기간 필터 추가", "지역 필터 추가")) }
            jsonPath("$.data.commits[0].sha") { value("c2") }
            jsonPath("$.data.commits[0].shortSha") { value("c2") }
            jsonPath("$.data.commits[0].authorName") { value("개발자") }
            jsonPath("$.data.commits[0].committedAt") { isNotEmpty() }
            jsonPath("$.data.truncated") { value(false) }
        }
    }

    @Test
    fun `처음 공개하는 앱은 템플릿 저장소의 기본 브랜치와 비교해 Fork 이후 커밋을 준다`() {
        jdbcTemplate.update("UPDATE app SET deploy_image_name = NULL WHERE app_id = ?", projectId)
        deployed(dev = DEV_RELEASE to DEV_IMAGE, prod = null)
        gitLab.comparisons[Comparison(REPO, "main", HEAD_SHA, templateProjectId)] =
            listOf(commit("c1", "판매가격 차트 추가", "2026-10-20T10:00:00+09:00"))

        commits(ownerId).andExpect {
            status { isOk() }
            jsonPath("$.data.previousImageName") { value(null) }
            jsonPath("$.data.firstRelease") { value(true) }
            jsonPath("$.data.commits[*].title") { value(contains("판매가격 차트 추가")) }
        }
    }

    @Test
    fun `커밋이 50개를 넘으면 최근 50개만 주고 truncated다`() {
        gitLab.comparisons[Comparison(REPO, BASE_SHA, HEAD_SHA)] =
            (1..55).map { commit("c$it", "커밋 $it", OffsetDateTime.parse("2026-10-01T00:00:00+09:00").plusHours(it.toLong()).toString()) }

        commits(ownerId).andExpect {
            status { isOk() }
            jsonPath("$.data.commits") { value(hasSize<Any>(50)) }
            jsonPath("$.data.commits[0].title") { value("커밋 55") }
            jsonPath("$.data.commits[49].title") { value("커밋 6") }
            jsonPath("$.data.truncated") { value(true) }
        }
    }

    @Test
    fun `관리자도 볼 수 있고, 다른 현업자는 403, 토큰이 없으면 401이다`() {
        gitLab.comparisons[Comparison(REPO, BASE_SHA, HEAD_SHA)] = emptyList()

        commits(adminId).andExpect { status { isOk() } }
        commits(otherId).andExpect { error(403, "ERR-COMMON-03") }
        mockMvc.get("/api/v1/projects/$projectId/deployments/release/commits").andExpect { error(401, "ERR-COMMON-02") }
        mockMvc
            .get(
                "/api/v1/projects/999999/deployments/release/commits",
            ) { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId)) }
            .andExpect { error(404, "ERR-PROJ-01") }
    }

    @Test
    fun `공개된 버전과 같은 버전이면 바뀐 커밋이 없고, 공개할 버전이 없으면 DEP-02와 같은 오류다`() {
        jdbcTemplate.update("UPDATE app SET develop_image_name = deploy_image_name WHERE app_id = ?", projectId)
        commits(ownerId).andExpect {
            status { isOk() }
            jsonPath("$.data.firstRelease") { value(false) }
            jsonPath("$.data.commits") { isEmpty() }
            jsonPath("$.data.truncated") { value(false) }
        }

        jdbcTemplate.update("UPDATE app SET develop_image_name = NULL WHERE app_id = ?", projectId)
        // 같은 트랜잭션에서 앞 요청이 읽어 둔 앱을 버리고 바뀐 값을 다시 읽게 합니다.
        entityManager.clear()
        commits(ownerId).andExpect { error(409, "ERR-DEP-09") }
    }

    @Test
    fun `배포 기록에서 커밋을 찾지 못하거나 비교할 수 없으면 ERR-DEP-11이다`() {
        // 비교 결과가 없음(GitLab 404): 커밋이 저장소에 없습니다.
        commits(ownerId).andExpect { error(404, "ERR-DEP-11") }

        // 이전 공개 버전의 빌드 기록이 Jenkins 보관 기간이 지나 없습니다.
        jenkins.reset()
        built(DEV_RELEASE, DEV_IMAGE, HEAD_SHA)
        gitLab.comparisons[Comparison(REPO, BASE_SHA, HEAD_SHA)] = emptyList()
        commits(ownerId).andExpect { error(404, "ERR-DEP-11") }

        // 빌드 결과의 이미지가 release의 이미지와 다르면 그 커밋을 믿지 않습니다.
        built(PROD_RELEASE, "registry/oil-stock@sha256:${"c".repeat(64)}", BASE_SHA)
        commits(ownerId).andExpect { error(404, "ERR-DEP-11") }

        // 배포 정의 저장소 설정이 없습니다.
        built(PROD_RELEASE, PROD_IMAGE, BASE_SHA)
        commits(ownerId).andExpect { status { isOk() } }
        store.enabled = false
        commits(ownerId).andExpect { error(404, "ERR-DEP-11") }
    }

    @Test
    fun `GitLab 장애는 ERR-COMMON-07이다`() {
        gitLab.failOnCompare = true

        commits(ownerId).andExpect { error(502, "ERR-COMMON-07") }
    }

    /** 배포 정의 저장소의 주소별 release와 release의 산출물입니다. */
    private fun deployed(
        dev: Pair<String, String>?,
        prod: Pair<String, String>?,
    ) {
        val path = "apps/$appJob"
        store.files.keys.removeIf { it.startsWith("$path/") }
        store.files["$path/routing.yaml"] =
            buildString {
                dev?.let { append("dev:\n  release: ${it.first}\n") }
                prod?.let { append("prod:\n  release: ${it.first}\n") }
            }
        listOfNotNull(dev, prod).forEach { (release, image) ->
            store.files["$path/releases/$release/values.yaml"] = "release: $release\nnamespace: app-$projectId\nimage: $image\n"
        }
    }

    /** release(배포 ID)의 Jenkins 빌드 결과입니다. */
    private fun built(
        release: String,
        imageName: String,
        commitSha: String,
    ) = jenkins.putRun(
        appJob,
        release,
        PipelineRun(PipelineStatus.SUCCEEDED, report = PipelineReport(commitSha = commitSha, imageName = imageName)),
    )

    private fun commit(
        sha: String,
        title: String,
        committedAt: String,
        parents: List<String> = listOf("parent"),
    ) = GitLabCommit(sha, sha, title, "개발자", OffsetDateTime.parse(committedAt), parents)

    private fun commits(memberId: Long): ResultActionsDsl =
        mockMvc.get("/api/v1/projects/$projectId/deployments/release/commits") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId))
        }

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

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))

    private companion object {
        const val REPO = "gscode-apps/oil-stock"
        const val DEV_RELEASE = "1-0123456789abcdef0123456789abcdef"
        const val PROD_RELEASE = "1-fedcba9876543210fedcba9876543210"
        const val HEAD_SHA = "head0000"
        const val BASE_SHA = "base0000"
        val DEV_IMAGE = "registry/oil-stock@sha256:${"a".repeat(64)}"
        val PROD_IMAGE = "registry/oil-stock@sha256:${"b".repeat(64)}"
    }
}
