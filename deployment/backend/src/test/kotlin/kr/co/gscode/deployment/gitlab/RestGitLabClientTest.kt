package kr.co.gscode.deployment.gitlab

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.ResponseCreator
import org.springframework.test.web.client.match.MockRestRequestMatchers.content
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withException
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient
import java.io.IOException
import java.time.Duration
import java.time.OffsetDateTime
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RestGitLabClientTest {
    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val pauses = mutableListOf<Duration>()
    private val client = RestGitLabClient(GitLabProperties(BASE_URL, TOKEN, ""), builder) { pauses.add(it) }

    @Test
    fun `경로를 인코딩해 저장소를 조회하고 토큰을 헤더로 보낸다`() {
        server
            .expect(requestTo("$API/projects/group%2Fsub%2Fapp"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("PRIVATE-TOKEN", TOKEN))
            .andRespond(withSuccess(projectJson(7, "group/sub/app"), MediaType.APPLICATION_JSON))

        val project = client.findProject("group/sub/app")

        assertEquals(GitLabProject(7, "group/sub/app", "main", "$BASE_URL/group/sub/app", "$BASE_URL/group/sub/app.git"), project)
        server.verify()
    }

    @Test
    fun `없거나 권한이 없는 저장소는 null이다`() {
        server.expect(requestTo("$API/projects/group%2Fmissing")).andRespond(withStatus(HttpStatus.NOT_FOUND))
        server.expect(requestTo("$API/projects/group%2Fprivate")).andRespond(withStatus(HttpStatus.FORBIDDEN))

        assertNull(client.findProject("group/missing"))
        assertNull(client.findProject("group/private"))
    }

    @Test
    fun `GitLab 오류나 네트워크 오류는 ERR-COMMON-07이다`() {
        server.expect(requestTo("$API/projects/group%2Fapp")).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR))
        server.expect(requestTo("$API/projects/group%2Fapp")).andRespond(withStatus(HttpStatus.UNAUTHORIZED))
        server.expect(requestTo("$API/projects/group%2Fapp")).andRespond(withException(IOException("연결 실패")))

        repeat(3) { assertErrorCode(ErrorCode.EXTERNAL_SYSTEM_ERROR) { client.findProject("group/app") } }
    }

    @Test
    fun `설정이 없으면 호출하지 않고 ERR-COMMON-07이다`() {
        val unconfigured = RestGitLabClient(GitLabProperties("", "", ""))

        assertErrorCode(ErrorCode.EXTERNAL_SYSTEM_ERROR) { unconfigured.findProject("group/app") }
    }

    @Test
    fun `이름·경로·네임스페이스·설명을 담아 Fork한다`() {
        server
            .expect(requestTo("$API/projects/42/fork"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(
                content().json(
                    """{"name": "oil-stock", "path": "oil-stock", "namespace_path": "gscode-apps", "description": "유류 재고 대시보드"}""",
                    true,
                ),
            ).andRespond(
                withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body(projectJson(43, "gscode-apps/oil-stock")),
            )

        val fork = client.forkProject(42, "oil-stock", "oil-stock", "gscode-apps", "유류 재고 대시보드")

        assertEquals("gscode-apps/oil-stock", fork.pathWithNamespace)
        server.verify()
    }

    @Test
    fun `네임스페이스와 설명이 없으면 보내지 않는다`() {
        server
            .expect(requestTo("$API/projects/42/fork"))
            .andExpect(content().json("""{"name": "oil-stock", "path": "oil-stock"}""", true))
            .andRespond(created(projectJson(43, "bot/oil-stock")))

        client.forkProject(42, "oil-stock", "oil-stock", null)

        server.verify()
    }

    @Test
    fun `같은 이름이나 경로의 저장소가 있어 Fork가 409이면 본문과 관계없이 ERR-REPO-04다`() {
        val bodies =
            listOf(
                """{"message": {"name": ["has already been taken"]}}""",
                """{"message": {"path": ["has already been taken"]}}""",
                "not json",
                "",
            )
        bodies.forEach { body ->
            server
                .expect(requestTo("$API/projects/42/fork"))
                .andRespond(withStatus(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_JSON).body(body))
        }

        repeat(bodies.size) {
            assertErrorCode(ErrorCode.REPO_PATH_DUPLICATED) { client.forkProject(42, "oil-stock", "oil-stock", null) }
        }
        server.verify()
    }

    @Test
    fun `Fork 409 본문에서 이름 충돌과 경로 충돌을 구분한다`() {
        assertEquals(setOf("name"), client.forkConflictFields("""{"message": {"name": ["has already been taken"], "path": []}}"""))
        assertEquals(setOf("path"), client.forkConflictFields("""{"message": {"project_namespace.path": ["has already been taken"]}}"""))
        assertEquals(
            setOf("name", "path"),
            client.forkConflictFields("""{"message": ["Name has already been taken", "Path has already been taken"]}"""),
        )
        assertEquals(setOf("name"), client.forkConflictFields("""{"message": "Name has already been taken"}"""))
        assertEquals(emptySet(), client.forkConflictFields("""{"message": {"namespace": ["is not valid"]}}"""))
        assertEquals(emptySet(), client.forkConflictFields("""{"message": "Namespace is not valid"}"""))
        assertEquals(emptySet(), client.forkConflictFields("not json"))
    }

    @Test
    fun `브랜치와 최근 커밋을 읽는다`() {
        server
            .expect(requestTo("$API/projects/group%2Fapp/repository/branches?per_page=100"))
            .andRespond(
                withSuccess(
                    """
                    [{
                      "name": "main", "default": true, "protected": true, "merged": false,
                      "commit": {
                        "id": "0123456789abcdef", "short_id": "01234567", "title": "첫 커밋",
                        "author_name": "개발자", "committed_date": "2026-10-19T10:00:00.000+09:00"
                      }
                    }]
                    """.trimIndent(),
                    MediaType.APPLICATION_JSON,
                ),
            )

        val branch = checkNotNull(client.listBranches("group/app")).single()

        assertEquals("main", branch.name)
        assertTrue(branch.isDefault && branch.isProtected)
        assertEquals(GitLabCommit("0123456789abcdef", "01234567", "첫 커밋", "개발자", branch.commit.committedDate), branch.commit)
        assertTrue(branch.commit.committedDate.isEqual(OffsetDateTime.parse("2026-10-19T10:00:00+09:00")))
    }

    @Test
    fun `브랜치 이름이나 커밋 SHA로 커밋을 찾는다`() {
        server
            .expect(requestTo("$API/projects/group%2Fapp/repository/commits/feature%2Flogin"))
            .andRespond(
                withSuccess(
                    """
                    {
                      "id": "0123456789abcdef", "short_id": "01234567", "title": "로그인 추가",
                      "author_name": "개발자", "committed_date": "2026-10-19T10:00:00.000+09:00"
                    }
                    """.trimIndent(),
                    MediaType.APPLICATION_JSON,
                ),
            )

        val commit = checkNotNull(client.findCommit("group/app", "feature/login"))

        assertEquals("0123456789abcdef", commit.id)
        server.verify()
    }

    @Test
    fun `없는 브랜치·커밋은 null이다`() {
        server.expect(requestTo("$API/projects/group%2Fapp/repository/commits/missing")).andRespond(withStatus(HttpStatus.NOT_FOUND))

        assertNull(client.findCommit("group/app", "missing"))
    }

    @Test
    fun `커밋의 파일을 읽고, 파일이 없으면 null이다`() {
        server
            .expect(requestTo("$API/projects/group%2Fapp/repository/files/gscode.yaml/raw?ref=0123456789abcdef"))
            .andRespond(withSuccess("capabilities: [app-db-migrate-only]\n", MediaType.TEXT_PLAIN))
        server
            .expect(requestTo("$API/projects/group%2Fapp/repository/files/gscode.yaml/raw?ref=fedcba9876543210"))
            .andRespond(withStatus(HttpStatus.NOT_FOUND))

        assertEquals("capabilities: [app-db-migrate-only]\n", client.readFile("group/app", "0123456789abcdef", "gscode.yaml"))
        assertNull(client.readFile("group/app", "fedcba9876543210", "gscode.yaml"))
        server.verify()
    }

    @Test
    fun `두 커밋을 비교해 to에만 있는 커밋과 부모를 읽고, 변경 파일은 읽지 않는다`() {
        server
            .expect(requestTo("$API/projects/group%2Fapp/repository/compare?from=aaa111&to=bbb222&straight=false"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(
                withSuccess(
                    """
                    {
                      "commit": null,
                      "commits": [
                        {
                          "id": "c1", "short_id": "c1", "title": "필터 추가", "author_name": "개발자",
                          "committed_date": "2026-10-20T10:00:00.000+09:00", "parent_ids": ["aaa111"]
                        },
                        {
                          "id": "c2", "short_id": "c2", "title": "Merge branch 'feature'", "author_name": "개발자",
                          "committed_date": "2026-10-21T10:00:00.000+09:00", "parent_ids": ["c1", "f1"]
                        }
                      ],
                      "diffs": [{ "diff": "@@ -1 +1 @@", "new_path": "a.ts" }],
                      "compare_timeout": false, "compare_same_ref": false
                    }
                    """.trimIndent(),
                    MediaType.APPLICATION_JSON,
                ),
            )

        val commits = checkNotNull(client.compareCommits("group/app", "aaa111", "bbb222"))

        assertEquals(listOf("필터 추가", "Merge branch 'feature'"), commits.map { it.title })
        assertEquals(listOf(listOf("aaa111"), listOf("c1", "f1")), commits.map { it.parentIds })
        server.verify()
    }

    @Test
    fun `다른 저장소(템플릿)의 브랜치와 비교할 때 from_project_id를 보낸다`() {
        server
            .expect(requestTo("$API/projects/group%2Fapp/repository/compare?from=main&to=bbb222&straight=false&from_project_id=42"))
            .andRespond(withSuccess("""{"commits": []}""", MediaType.APPLICATION_JSON))

        assertEquals(emptyList(), client.compareCommits("group/app", "main", "bbb222", 42))
        server.verify()
    }

    @Test
    fun `비교할 저장소나 커밋이 없으면 null이고, GitLab 오류는 ERR-COMMON-07이다`() {
        server
            .expect(requestTo("$API/projects/group%2Fapp/repository/compare?from=gone&to=bbb222&straight=false"))
            .andRespond(withStatus(HttpStatus.NOT_FOUND))
        server
            .expect(requestTo("$API/projects/group%2Fapp/repository/compare?from=aaa111&to=bbb222&straight=false"))
            .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR))

        assertNull(client.compareCommits("group/app", "gone", "bbb222"))
        assertErrorCode(ErrorCode.EXTERNAL_SYSTEM_ERROR) { client.compareCommits("group/app", "aaa111", "bbb222") }
    }

    @Test
    fun `없는 저장소의 브랜치는 null이다`() {
        server
            .expect(
                requestTo("$API/projects/group%2Fmissing/repository/branches?per_page=100"),
            ).andRespond(withStatus(HttpStatus.NOT_FOUND))

        assertNull(client.listBranches("group/missing"))
    }

    @Test
    fun `이메일로 Developer 권한 초대를 보내고, 이미 회원이면 성공으로 본다`() {
        server
            .expect(requestTo("$API/projects/gscode-apps%2Foil-stock-1/invitations"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(content().json("""{"email": "owner@example.com", "access_level": 30}""", true))
            .andRespond(created("""{"status": "success"}"""))
        server
            .expect(requestTo("$API/projects/gscode-apps%2Foil-stock-1/invitations"))
            .andRespond(created("""{"status": "error", "message": {"owner@example.com": "Already a member"}}"""))
        server
            .expect(requestTo("$API/projects/gscode-apps%2Foil-stock-1/invitations"))
            .andRespond(created("""{"status": "error", "message": {"owner@example.com": "Invite email is invalid"}}"""))

        repeat(2) { client.inviteMember("gscode-apps/oil-stock-1", "owner@example.com", GitLabAccessLevel.DEVELOPER) }
        assertErrorCode(ErrorCode.EXTERNAL_SYSTEM_ERROR) {
            client.inviteMember("gscode-apps/oil-stock-1", "owner@example.com", GitLabAccessLevel.DEVELOPER)
        }
        server.verify()
    }

    @Test
    fun `그룹에서 요청한 권한보다 높은 권한을 물려받아 거부되면 성공으로 본다`() {
        server
            .expect(requestTo("$API/projects/gscode%2Ffuel-price-1/invitations"))
            .andRespond(
                created(
                    """
                    {"status": "error", "message": {"owner@example.com":
                      "Access level should be greater than or equal to Owner inherited membership from group gscode"}}
                    """.trimIndent(),
                ),
            )
        server
            .expect(requestTo("$API/projects/gscode%2Ffuel-price-1/invitations"))
            .andRespond(created("""{"status": "error", "message": {"owner@example.com": "Access level is not included in the list"}}"""))

        client.inviteMember("gscode/fuel-price-1", "owner@example.com", GitLabAccessLevel.DEVELOPER)
        assertErrorCode(ErrorCode.EXTERNAL_SYSTEM_ERROR) {
            client.inviteMember("gscode/fuel-price-1", "owner@example.com", GitLabAccessLevel.DEVELOPER)
        }
        server.verify()
    }

    @Test
    fun `개인 저장소 Owner 본인의 회원 변경 거절은 실제 소유권 확인 후 성공으로 본다`() {
        expectMemberUpdateDenied()
        server.expect(requestTo("$API/user")).andExpect(header("PRIVATE-TOKEN", TOKEN)).andRespond(
            withSuccess("""{"id": 7, "email": "OWNER@example.com"}""", MediaType.APPLICATION_JSON),
        )
        server.expect(requestTo("$API/projects/owner%2Fapp")).andRespond(
            withSuccess("""{"owner": {"id": 7}, "namespace": {"kind": "user"}}""", MediaType.APPLICATION_JSON),
        )

        client.inviteMember("owner/app", "owner@example.com", GitLabAccessLevel.DEVELOPER)

        server.verify()
    }

    @Test
    fun `회원 변경 거절의 초대 주소가 토큰 소유자와 다르면 성공으로 처리하지 않는다`() {
        expectMemberUpdateDenied()
        server.expect(requestTo("$API/user")).andRespond(
            withSuccess("""{"id": 7, "email": "someone@example.com"}""", MediaType.APPLICATION_JSON),
        )

        assertErrorCode(ErrorCode.EXTERNAL_SYSTEM_ERROR) {
            client.inviteMember("owner/app", "owner@example.com", GitLabAccessLevel.DEVELOPER)
        }
        server.verify()
    }

    @Test
    fun `토큰 사용자 이메일만 같고 저장소 Owner가 다르면 회원 변경 거절을 유지한다`() {
        expectMemberUpdateDenied()
        server.expect(requestTo("$API/user")).andRespond(
            withSuccess("""{"id": 7, "email": "owner@example.com"}""", MediaType.APPLICATION_JSON),
        )
        server.expect(requestTo("$API/projects/owner%2Fapp")).andRespond(
            withSuccess("""{"owner": {"id": 99}, "namespace": {"kind": "user"}}""", MediaType.APPLICATION_JSON),
        )

        assertErrorCode(ErrorCode.EXTERNAL_SYSTEM_ERROR) {
            client.inviteMember("owner/app", "owner@example.com", GitLabAccessLevel.DEVELOPER)
        }
        server.verify()
    }

    @Test
    fun `Owner 정보가 같아도 그룹 저장소의 회원 변경 거절은 성공으로 처리하지 않는다`() {
        expectMemberUpdateDenied()
        server.expect(requestTo("$API/user")).andRespond(
            withSuccess("""{"id": 7, "email": "owner@example.com"}""", MediaType.APPLICATION_JSON),
        )
        server.expect(requestTo("$API/projects/owner%2Fapp")).andRespond(
            withSuccess("""{"owner": {"id": 7}, "namespace": {"kind": "group"}}""", MediaType.APPLICATION_JSON),
        )

        assertErrorCode(ErrorCode.EXTERNAL_SYSTEM_ERROR) {
            client.inviteMember("owner/app", "owner@example.com", GitLabAccessLevel.DEVELOPER)
        }
        server.verify()
    }

    @Test
    fun `Owner 조회가 실패하면 회원 변경 거절을 성공으로 처리하지 않는다`() {
        expectMemberUpdateDenied()
        server.expect(requestTo("$API/user")).andRespond(withStatus(HttpStatus.UNAUTHORIZED))

        assertErrorCode(ErrorCode.EXTERNAL_SYSTEM_ERROR) {
            client.inviteMember("owner/app", "owner@example.com", GitLabAccessLevel.DEVELOPER)
        }
        server.verify()
    }

    private fun expectMemberUpdateDenied() {
        server.expect(requestTo("$API/projects/owner%2Fapp/invitations")).andRespond(
            created("""{"status": "error", "message": {"owner@example.com": "not authorized to update member"}}"""),
        )
    }

    @Test
    fun `기본 브랜치 보호를 지운 뒤 Developer도 push·merge하고 force push는 막도록 다시 만든다`() {
        server
            .expect(requestTo("$API/projects/gscode-apps%2Foil-stock-1/protected_branches/main"))
            .andExpect(method(HttpMethod.DELETE))
            .andRespond(withStatus(HttpStatus.NOT_FOUND))
        server
            .expect(requestTo("$API/projects/gscode-apps%2Foil-stock-1/protected_branches"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(
                content().json(
                    """{"name": "main", "push_access_level": 30, "merge_access_level": 30, "allow_force_push": false}""",
                    true,
                ),
            ).andRespond(created("""{"name": "main"}"""))

        client.protectBranch("gscode-apps/oil-stock-1", "main", GitLabAccessLevel.DEVELOPER)

        server.verify()
    }

    @Test
    fun `보호를 지운 뒤 GitLab 기본 보호가 먼저 생겨 409이면 다시 지우고 만든다`() {
        expectUnprotect(HttpStatus.NOT_FOUND)
        expectProtect(withStatus(HttpStatus.CONFLICT))
        expectUnprotect(HttpStatus.NO_CONTENT)
        expectProtect(created("""{"name": "main"}"""))

        client.protectBranch("gscode-apps/oil-stock-1", "main", GitLabAccessLevel.DEVELOPER)

        assertEquals(listOf(Duration.ofSeconds(1)), pauses)
        server.verify()
    }

    @Test
    fun `보호를 만들 때 409가 계속되면 정해진 횟수만 다시 시도하고 ERR-COMMON-07이다`() {
        repeat(5) {
            expectUnprotect(HttpStatus.NO_CONTENT)
            expectProtect(withStatus(HttpStatus.CONFLICT))
        }

        assertErrorCode(ErrorCode.EXTERNAL_SYSTEM_ERROR) {
            client.protectBranch("gscode-apps/oil-stock-1", "main", GitLabAccessLevel.DEVELOPER)
        }

        assertEquals(4, pauses.size)
        server.verify()
    }

    @Test
    fun `보호를 만들 때 409가 아닌 오류는 다시 시도하지 않는다`() {
        expectUnprotect(HttpStatus.NOT_FOUND)
        expectProtect(withStatus(HttpStatus.FORBIDDEN))

        assertErrorCode(ErrorCode.EXTERNAL_SYSTEM_ERROR) {
            client.protectBranch("gscode-apps/oil-stock-1", "main", GitLabAccessLevel.DEVELOPER)
        }

        assertTrue(pauses.isEmpty())
        server.verify()
    }

    @Test
    fun `저장소 이름만 바꾸고, 저장소를 지울 때 이미 없으면 성공으로 본다`() {
        server
            .expect(requestTo("$API/projects/gscode-apps%2Foil-stock-1"))
            .andExpect(method(HttpMethod.PUT))
            .andExpect(content().json("""{"name": "oil-admin"}""", true))
            .andRespond(withSuccess(projectJson(43, "gscode-apps/oil-stock-1"), MediaType.APPLICATION_JSON))
        server
            .expect(requestTo("$API/projects/gscode-apps%2Foil-stock-1"))
            .andExpect(method(HttpMethod.DELETE))
            .andRespond(withStatus(HttpStatus.ACCEPTED))
        server.expect(requestTo("$API/projects/gscode-apps%2Fgone")).andRespond(withStatus(HttpStatus.NOT_FOUND))
        server.expect(requestTo("$API/projects/gscode-apps%2Fdenied")).andRespond(withStatus(HttpStatus.FORBIDDEN))

        client.renameProject("gscode-apps/oil-stock-1", "oil-admin")
        client.deleteProject("gscode-apps/oil-stock-1")
        client.deleteProject("gscode-apps/gone")
        assertErrorCode(ErrorCode.EXTERNAL_SYSTEM_ERROR) { client.deleteProject("gscode-apps/denied") }
        server.verify()
    }

    private fun assertErrorCode(
        expected: ErrorCode,
        block: () -> Unit,
    ) {
        assertEquals(expected, assertFailsWith<BusinessException> { block() }.errorCode)
    }

    private fun expectUnprotect(status: HttpStatus) {
        server
            .expect(requestTo("$API/projects/gscode-apps%2Foil-stock-1/protected_branches/main"))
            .andExpect(method(HttpMethod.DELETE))
            .andRespond(withStatus(status))
    }

    private fun expectProtect(response: ResponseCreator) {
        server
            .expect(requestTo("$API/projects/gscode-apps%2Foil-stock-1/protected_branches"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(
                content().json(
                    """{"name": "main", "push_access_level": 30, "merge_access_level": 30, "allow_force_push": false}""",
                    true,
                ),
            ).andRespond(response)
    }

    private fun created(json: String) = withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body(json)

    private fun projectJson(
        id: Long,
        path: String,
    ) = """
        {
          "id": $id, "name": "app", "path_with_namespace": "$path", "default_branch": "main",
          "web_url": "$BASE_URL/$path", "http_url_to_repo": "$BASE_URL/$path.git", "visibility": "private"
        }
        """.trimIndent()

    private companion object {
        const val BASE_URL = "https://gitlab.example.com"
        const val API = "$BASE_URL/api/v4"
        const val TOKEN = "test-token"
    }
}
