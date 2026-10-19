package kr.co.gscode.deployment.project

import jakarta.persistence.EntityManager
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.gitlab.FakeGitLabClient
import kr.co.gscode.deployment.gitlab.FakeGitLabClient.Companion.branch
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
import kotlin.test.assertNull

/** REPO-01·02·04 통합 테스트입니다. GitLab은 [FakeGitLabClient]로 바꿉니다(test 프로필: base-url gitlab.example.com, fork-namespace gscode-apps). */
@IntegrationTest
@Transactional
class ProjectRepoApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val gitLab: FakeGitLabClient,
    @Autowired private val entityManager: EntityManager,
) {
    private var ownerId = 0L
    private var otherId = 0L
    private var adminId = 0L
    private var projectId = 0L
    private var templateProjectId = 0L

    @BeforeEach
    fun setUp() {
        gitLab.reset()
        templateProjectId = gitLab.addProject("templates/frontend").id
        ownerId = insertMember("owner", "DEVELOPER")
        otherId = insertMember("other", "DEVELOPER")
        adminId = insertMember("admin", "ADMIN")
        val templateId =
            queryForId(
                "INSERT INTO template (name, repo_url) VALUES ('frontend', 'https://gitlab.example.com/templates/frontend') RETURNING template_id",
            )
        projectId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain)
                VALUES ('유류 재고 대시보드', 'FE_ONLY', 'DASHBOARD', $ownerId, $templateId, 'oil-stock') RETURNING app_id
                """.trimIndent(),
            )
    }

    @Test
    fun `템플릿 저장소를 프로젝트 도메인 경로로 Fork하고 저장소를 연결한다`() {
        fork(ownerId).andExpect {
            status { isCreated() }
            jsonPath("$.data.projectId") { value(projectId) }
            jsonPath("$.data.repoUrl") { value("gscode-apps/oil-stock") }
            jsonPath("$.data.webUrl") { value("https://gitlab.example.com/gscode-apps/oil-stock") }
            jsonPath("$.data.httpCloneUrl") { value("https://gitlab.example.com/gscode-apps/oil-stock.git") }
            jsonPath("$.data.defaultBranch") { value("main") }
        }

        assertEquals(listOf(FakeGitLabClient.ForkRequest(templateProjectId, "oil-stock", "oil-stock", "gscode-apps")), gitLab.forkRequests)
        assertEquals("gscode-apps/oil-stock", repoUrl())
    }

    @Test
    fun `이미 저장소가 있으면 Fork와 연결 모두 ERR-REPO-01이다`() {
        fork(ownerId).andExpect { status { isCreated() } }

        fork(ownerId).andExpect { error(409, "ERR-REPO-01") }
        gitLab.addProject("team/existing-app")
        link(ownerId, "team/existing-app").andExpect { error(409, "ERR-REPO-01") }
        assertEquals(1, gitLab.forkRequests.size)
    }

    @Test
    fun `Fork는 소유자만 할 수 있다`() {
        fork(otherId).andExpect { error(403, "ERR-COMMON-03") }
        fork(adminId).andExpect { error(403, "ERR-COMMON-03") }
        assertEquals(0, gitLab.forkRequests.size)
    }

    @Test
    fun `템플릿 저장소가 GitLab에 없으면 ERR-REPO-02다`() {
        gitLab.reset()

        fork(ownerId).andExpect { error(404, "ERR-REPO-02") }
    }

    @Test
    fun `같은 경로의 저장소가 이미 있으면 ERR-REPO-04이고 연결하지 않는다`() {
        gitLab.addProject("gscode-apps/oil-stock")

        fork(ownerId).andExpect { error(409, "ERR-REPO-04") }
        assertNull(repoUrl())
    }

    @Test
    fun `기존 저장소는 URL로 연결하고 경로로 저장한다`() {
        gitLab.addProject("team/existing-app")

        link(ownerId, "https://gitlab.example.com/team/existing-app.git").andExpect {
            status { isCreated() }
            jsonPath("$.data.repoUrl") { value("team/existing-app") }
        }
        assertEquals("team/existing-app", repoUrl())
    }

    @Test
    fun `저장소 연결은 소유자와 관리자가 할 수 있다`() {
        gitLab.addProject("team/existing-app")

        link(otherId, "team/existing-app").andExpect { error(403, "ERR-COMMON-03") }
        link(adminId, "team/existing-app").andExpect { status { isCreated() } }
    }

    @Test
    fun `다른 GitLab 주소는 400, GitLab에 없는 저장소는 ERR-REPO-02다`() {
        link(ownerId, "https://github.com/team/app").andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[0].field") { value("repoUrl") }
        }
        link(ownerId, "team/missing").andExpect { error(404, "ERR-REPO-02") }
        assertNull(repoUrl())
    }

    @Test
    fun `브랜치는 기본 브랜치를 먼저, 나머지는 최근 커밋 순으로 준다`() {
        gitLab.addProject(
            "team/existing-app",
            listOf(
                branch("old-feature", "2026-10-01T10:00:00+09:00"),
                branch("main", "2026-10-10T10:00:00+09:00", isDefault = true),
                branch("new-feature", "2026-10-18T10:00:00+09:00"),
            ),
        )
        link(ownerId, "team/existing-app")

        branches(ownerId).andExpect {
            status { isOk() }
            jsonPath("$.data.length()") { value(3) }
            jsonPath("$.data[0].name") { value("main") }
            jsonPath("$.data[1].name") { value("new-feature") }
            jsonPath("$.data[2].name") { value("old-feature") }
            jsonPath("$.data[0].isDefault") { value(true) }
            jsonPath("$.data[0].isProtected") { value(true) }
            jsonPath("$.data[0].lastCommit.shortSha") { value("main-0123") }
            jsonPath("$.data[0].lastCommit.title") { value("main 최근 커밋") }
            jsonPath("$.data[0].lastCommit.committedAt") { value("2026-10-10T10:00:00+09:00") }
        }
        branches(adminId).andExpect { status { isOk() } }
        branches(otherId).andExpect { error(403, "ERR-COMMON-03") }
    }

    @Test
    fun `저장소가 없거나 GitLab에서 사라졌으면 브랜치 조회가 실패한다`() {
        branches(ownerId).andExpect { error(400, "ERR-REPO-03") }

        jdbcTemplate.update("UPDATE app SET repo_url = 'team/deleted-app'")
        entityManager.clear()
        branches(ownerId).andExpect { error(404, "ERR-REPO-02") }

        mockMvc
            .get("/api/v1/projects/999999/repository/branches") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId)) }
            .andExpect { error(404, "ERR-PROJ-01") }
    }

    private fun fork(memberId: Long): ResultActionsDsl =
        mockMvc.post("/api/v1/projects/$projectId/repository/fork") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId)) }

    private fun link(
        memberId: Long,
        repoUrl: String,
    ): ResultActionsDsl =
        mockMvc.post("/api/v1/projects/$projectId/repository/link") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId))
            contentType = MediaType.APPLICATION_JSON
            content = """{"repoUrl": "$repoUrl"}"""
        }

    private fun branches(memberId: Long): ResultActionsDsl =
        mockMvc.get(
            "/api/v1/projects/$projectId/repository/branches",
        ) { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId)) }

    private fun MockMvcResultMatchersDsl.error(
        httpStatus: Int,
        code: String,
    ) {
        status { isEqualTo(httpStatus) }
        jsonPath("$.error.code") { value(code) }
    }

    /** 요청이 테스트 트랜잭션 안에서 바꾼 값을 DB에 쓴 뒤 읽습니다. */
    private fun repoUrl(): String? {
        entityManager.flush()
        return jdbcTemplate.queryForObject("SELECT repo_url FROM app WHERE app_id = ?", String::class.java, projectId)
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
