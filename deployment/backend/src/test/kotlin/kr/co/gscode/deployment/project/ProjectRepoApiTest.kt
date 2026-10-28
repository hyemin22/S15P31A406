package kr.co.gscode.deployment.project

import jakarta.persistence.EntityManager
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.gitlab.FakeGitLabClient
import kr.co.gscode.deployment.gitlab.FakeGitLabClient.Companion.branch
import kr.co.gscode.deployment.gitlab.GitLabAccessLevel
import org.hamcrest.Matchers.matchesPattern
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
import kotlin.test.assertTrue

/** REPO-01·04 통합 테스트입니다. 기존 저장소 연결(REPO-02)은 ADR 0018로 없앴습니다. GitLab은 [FakeGitLabClient]로 바꿉니다(test 프로필: base-url gitlab.example.com, fork-namespace gscode-apps). */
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
    fun `저장소가 없는 프로젝트는 템플릿을 Fork하고 담당자를 Developer로 초대한 뒤 기본 브랜치를 연다`() {
        fork(ownerId).andExpect {
            status { isCreated() }
            jsonPath("$.data.projectId") { value(projectId) }
            jsonPath("$.data.repoUrl") { value(matchesPattern(REPO_PATH)) }
            jsonPath("$.data.webUrl") { value(matchesPattern("""https://gitlab\.example\.com/$REPO_PATH""")) }
            jsonPath("$.data.defaultBranch") { value("main") }
        }

        val path = checkNotNull(repoUrl())
        assertTrue(path.matches(Regex(REPO_PATH)))
        val request = gitLab.forkRequests.single()
        assertEquals(templateProjectId, request.sourceProjectId)
        assertEquals(path.substringAfter('/'), request.path)
        assertEquals(request.path, request.name)
        assertEquals("유류 재고 대시보드", request.description)
        assertEquals("gscode-apps", request.namespacePath)
        assertEquals(listOf(FakeGitLabClient.Invitation(path, "owner@example.com", GitLabAccessLevel.DEVELOPER)), gitLab.invitations)
        assertEquals(listOf(FakeGitLabClient.Protection(path, "main", GitLabAccessLevel.DEVELOPER)), gitLab.protections)
    }

    @Test
    fun `이미 저장소가 있으면 ERR-REPO-01이다`() {
        fork(ownerId).andExpect { status { isCreated() } }

        fork(ownerId).andExpect { error(409, "ERR-REPO-01") }
        assertEquals(1, gitLab.forkRequests.size)
    }

    @Test
    fun `Fork는 소유자만 할 수 있다`() {
        fork(otherId).andExpect { error(403, "ERR-COMMON-03") }
        fork(adminId).andExpect { error(403, "ERR-COMMON-03") }
        assertEquals(0, gitLab.forkRequests.size)
    }

    @Test
    fun `GitLab에 같은 이름이나 경로의 저장소가 있으면 접미사를 붙여 다시 Fork한다`() {
        gitLab.forkConflicts = 2

        fork(ownerId).andExpect { status { isCreated() } }

        val path = checkNotNull(repoUrl())
        assertTrue(path.matches(Regex("$REPO_PATH-3")))
        assertEquals(path.substringAfter('/'), gitLab.forkRequests.single().name)
    }

    @Test
    fun `다시 Fork해도 계속 겹치면 ERR-REPO-04이고 저장소를 연결하지 않는다`() {
        gitLab.forkConflicts = 3

        fork(ownerId).andExpect { error(409, "ERR-REPO-04") }

        assertEquals(0, gitLab.forkRequests.size)
        assertNull(repoUrl())
    }

    @Test
    fun `템플릿 저장소가 GitLab에 없으면 ERR-REPO-02다`() {
        gitLab.reset()

        fork(ownerId).andExpect { error(404, "ERR-REPO-02") }
    }

    @Test
    fun `초대에 실패하면 만든 저장소를 지우고 502로 응답한다`() {
        gitLab.failOnInvite = true

        fork(ownerId).andExpect { error(502, "ERR-COMMON-07") }

        val forked = "gscode-apps/" + gitLab.forkRequests.single().path
        assertEquals(listOf(forked), gitLab.deleted)
        assertNull(repoUrl())
    }

    @Test
    fun `만든 저장소를 지우지 못해도 원래 실패로 502를 응답한다`() {
        gitLab.failOnInvite = true
        gitLab.failOnDelete = true

        fork(ownerId).andExpect { error(502, "ERR-COMMON-07") }

        assertTrue(gitLab.exists("gscode-apps/" + gitLab.forkRequests.single().path))
        assertNull(repoUrl())
    }

    @Test
    fun `기존 저장소 연결 API는 없다`() {
        mockMvc
            .post("/api/v1/projects/$projectId/repository/link") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId))
                contentType = MediaType.APPLICATION_JSON
                content = """{"repoUrl": "team/existing-app"}"""
            }.andExpect { status { isNotFound() } }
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
        jdbcTemplate.update("UPDATE app SET repo_url = 'team/existing-app' WHERE app_id = ?", projectId)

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

    private companion object {
        /** `<네임스페이스>/<도메인>-<생성일시 yyyyMMddHHmmss>` */
        const val REPO_PATH = """gscode-apps/oil-stock-\d{14}"""
    }
}
