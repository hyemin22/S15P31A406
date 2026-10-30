package kr.co.gscode.deployment.manifest

import kr.co.gscode.deployment.gitlab.GitLabProperties
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.content
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient
import java.time.OffsetDateTime
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GitLabDeployManifestStoreTest {
    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val store =
        GitLabDeployManifestStore(
            GitLabProperties(BASE_URL, TOKEN, ""),
            DeployManifestProperties("$BASE_URL/group/gscode-deploy-manifests.git", "e2e/yejun"),
            builder,
        )

    @Test
    fun `저장소 경로와 파일 경로, 브랜치를 인코딩해 파일을 읽고, 없으면 null이다`() {
        server
            .expect(requestTo("$PROJECT/repository/files/apps%2Foil-stock-3%2Frouting.yaml/raw?ref=e2e%2Fyejun"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("PRIVATE-TOKEN", TOKEN))
            .andRespond(withSuccess("dev:\n  release: 3-a\n", MediaType.TEXT_PLAIN))
        server
            .expect(requestTo("$PROJECT/repository/files/apps%2Fnone.yaml/raw?ref=e2e%2Fyejun"))
            .andRespond(withStatus(HttpStatus.NOT_FOUND))

        assertEquals("dev:\n  release: 3-a\n", store.read("apps/oil-stock-3/routing.yaml"))
        assertNull(store.read("apps/none.yaml"))
        server.verify()
    }

    @Test
    fun `커밋 바로 앞의 파일은 첫 부모 커밋에서 읽고, 첫 커밋이면 null이다`() {
        server
            .expect(requestTo("$PROJECT/repository/commits/c2"))
            .andRespond(
                withSuccess(
                    """{"id": "c2", "short_id": "c2", "title": "t", "author_name": "a", "committed_date": "2026-10-30T10:00:00+09:00",
                       "parent_ids": ["c1"]}""",
                    MediaType.APPLICATION_JSON,
                ),
            )
        server
            .expect(requestTo("$PROJECT/repository/files/apps%2Foil-stock-3%2Frouting.yaml/raw?ref=c1"))
            .andRespond(withSuccess("dev:\n  release: 3-a\n", MediaType.TEXT_PLAIN))
        server
            .expect(requestTo("$PROJECT/repository/commits/c1"))
            .andRespond(
                withSuccess(
                    """{"id": "c1", "short_id": "c1", "title": "t", "author_name": "a", "committed_date": "2026-10-30T10:00:00+09:00",
                       "parent_ids": []}""",
                    MediaType.APPLICATION_JSON,
                ),
            )

        assertEquals("dev:\n  release: 3-a\n", store.readBefore("apps/oil-stock-3/routing.yaml", "c2"))
        assertNull(store.readBefore("apps/oil-stock-3/routing.yaml", "c1"))
        server.verify()
    }

    @Test
    fun `디렉터리 아래 파일만 돌려주고, 디렉터리가 없으면 빈 목록이다`() {
        server
            .expect(requestTo("$PROJECT/repository/tree?path=apps%2Foil-stock-3%2Freleases&ref=e2e%2Fyejun&recursive=true&per_page=100"))
            .andRespond(
                withSuccess(
                    """
                    [{"path": "apps/oil-stock-3/releases/3-a", "type": "tree"},
                     {"path": "apps/oil-stock-3/releases/3-a/values.yaml", "type": "blob"}]
                    """.trimIndent(),
                    MediaType.APPLICATION_JSON,
                ),
            )
        server
            .expect(requestTo("$PROJECT/repository/tree?path=apps%2Fnone&ref=e2e%2Fyejun&recursive=true&per_page=100"))
            .andRespond(withStatus(HttpStatus.NOT_FOUND))

        assertEquals(listOf("apps/oil-stock-3/releases/3-a/values.yaml"), store.listFiles("apps/oil-stock-3/releases"))
        assertEquals(emptyList(), store.listFiles("apps/none"))
    }

    @Test
    fun `변경을 만들기·고치기·지우기로 나눠 커밋 하나로 올리고, 바뀌지 않은 파일은 뺀다`() {
        server
            .expect(requestTo("$PROJECT/repository/commits"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(
                content().json(
                    """
                    {"branch": "e2e/yejun", "commit_message": "deploy: oil-stock-3 개발 배포 3-b",
                     "actions": [
                       {"action": "create", "file_path": "apps/oil-stock-3/releases/3-b/values.yaml", "content": "release: 3-b\n"},
                       {"action": "update", "file_path": "apps/oil-stock-3/routing.yaml", "content": "dev:\n  release: 3-b\n"},
                       {"action": "delete", "file_path": "apps/oil-stock-3/releases/3-a/values.yaml"}
                     ]}
                    """.trimIndent(),
                    true,
                ),
            ).andRespond(withSuccess(commitJson("abc123", "2026-10-21T10:00:00+09:00"), MediaType.APPLICATION_JSON))

        val commit =
            store.commit(
                "deploy: oil-stock-3 개발 배포 3-b",
                listOf(
                    FileChange("apps/oil-stock-3/app.yaml", "name: oil-stock-3\n", "name: oil-stock-3\n"),
                    FileChange("apps/oil-stock-3/releases/3-b/values.yaml", "release: 3-b\n", null),
                    FileChange("apps/oil-stock-3/routing.yaml", "dev:\n  release: 3-b\n", "dev:\n  release: 3-a\n"),
                    FileChange("apps/oil-stock-3/releases/3-a/values.yaml", null, "release: 3-a\n"),
                ),
            )

        assertEquals("abc123", commit.sha)
        assertEquals(OffsetDateTime.parse("2026-10-21T10:00:00+09:00").toInstant(), commit.committedAt.toInstant())
        server.verify()
    }

    @Test
    fun `파일을 만든 커밋은 경로 이력에서 그 경로를 새로 만든 커밋이다`() {
        server
            .expect(requestTo("$PROJECT/repository/commits?ref_name=e2e%2Fyejun&path=apps%2Fa%2Fvalues.yaml&per_page=100"))
            .andRespond(
                withSuccess(
                    "[${commitJson("newer", "2026-10-21T11:00:00+09:00")}, ${commitJson("first", "2026-10-21T10:00:00+09:00")}]",
                    MediaType.APPLICATION_JSON,
                ),
            )
        expectDiff("newer", diffJson("apps/a/values.yaml", "apps/a/values.yaml"))
        expectDiff("first", diffJson("apps/a/values.yaml", "apps/a/values.yaml", newFile = true))
        server
            .expect(requestTo("$PROJECT/repository/commits?ref_name=e2e%2Fyejun&path=apps%2Fnone&per_page=100"))
            .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON))

        assertEquals("first", store.findCreatingCommit("apps/a/values.yaml")?.sha)
        assertNull(store.findCreatingCommit("apps/none"))
        server.verify()
    }

    @Test
    fun `GitLab이 이전 release 파일의 이력까지 이어 붙여도 새 release를 만든 커밋을 찾는다`() {
        // 운영 2026-10-29 프로젝트 17(S15P31A406-372)의 이력입니다. 경로 이력에 하루 전 이전 release 커밋까지 붙어,
        // 마지막 커밋을 만든 커밋으로 보면 커밋 직후에도 10분 시간 초과로 실패가 됐습니다.
        val path = "apps/oil-price-dashboard-17/releases/17-6fab2568/values.yaml"
        server
            .expect(
                requestTo(
                    "$PROJECT/repository/commits?ref_name=e2e%2Fyejun" +
                        "&path=apps%2Foil-price-dashboard-17%2Freleases%2F17-6fab2568%2Fvalues.yaml&per_page=100",
                ),
            ).andRespond(
                withSuccess(
                    listOf(
                        commitJson("env-none", "2026-10-29T09:58:01+09:00"),
                        commitJson("deploy-6fab", "2026-10-29T09:55:10+09:00"),
                        commitJson("deploy-038b", "2026-10-29T09:40:34+09:00"),
                        commitJson("deploy-5ab9", "2026-10-28T15:31:17+09:00"),
                    ).joinToString(prefix = "[", postfix = "]"),
                    MediaType.APPLICATION_JSON,
                ),
            )
        expectDiff("env-none", diffJson(path, path))
        expectDiff("deploy-6fab", diffJson(path, path, newFile = true))

        val created = checkNotNull(store.findCreatingCommit(path))

        assertEquals("deploy-6fab", created.sha)
        assertEquals(OffsetDateTime.parse("2026-10-29T09:55:10+09:00").toInstant(), created.committedAt.toInstant())
        server.verify()
    }

    @Test
    fun `다른 경로에서 이름을 바꿔 만든 파일은 그 커밋을 만든 커밋으로 본다`() {
        server
            .expect(requestTo("$PROJECT/repository/commits?ref_name=e2e%2Fyejun&path=apps%2Fa%2Fnew.yaml&per_page=100"))
            .andRespond(
                withSuccess(
                    "[${commitJson("renamed", "2026-10-21T11:00:00+09:00")}, ${commitJson("old", "2026-10-20T10:00:00+09:00")}]",
                    MediaType.APPLICATION_JSON,
                ),
            )
        expectDiff("renamed", diffJson("apps/a/old.yaml", "apps/a/new.yaml", renamedFile = true))

        assertEquals("renamed", store.findCreatingCommit("apps/a/new.yaml")?.sha)
        server.verify()
    }

    @Test
    fun `두 커밋의 공통 조상이 앞 커밋이면 조상이다`() {
        server
            .expect(requestTo("$PROJECT/repository/merge_base?refs%5B%5D=c1&refs%5B%5D=c2"))
            .andRespond(withSuccess(commitJson("c1", "2026-10-21T10:00:00+09:00"), MediaType.APPLICATION_JSON))
        server
            .expect(requestTo("$PROJECT/repository/merge_base?refs%5B%5D=c3&refs%5B%5D=c2"))
            .andRespond(withSuccess(commitJson("c1", "2026-10-21T10:00:00+09:00"), MediaType.APPLICATION_JSON))

        assertTrue(store.isAncestor("c1", "c2"))
        assertFalse(store.isAncestor("c3", "c2"))
        assertTrue(store.isAncestor("same", "same"))
    }

    @Test
    fun `GitLab 오류나 설정이 없으면 ERR-COMMON-07이다`() {
        server.expect(requestTo("$PROJECT/repository/files/a.yaml/raw?ref=e2e%2Fyejun")).andRespond(withStatus(HttpStatus.FORBIDDEN))
        assertErrorCode { store.read("a.yaml") }

        val disabled = GitLabDeployManifestStore(GitLabProperties(BASE_URL, TOKEN, ""), DeployManifestProperties(""), RestClient.builder())
        assertFalse(disabled.isEnabled)
        assertErrorCode { disabled.read("a.yaml") }
    }

    private fun assertErrorCode(block: () -> Unit) {
        val error = assertFailsWith<BusinessException> { block() }
        assertEquals(ErrorCode.EXTERNAL_SYSTEM_ERROR, error.errorCode)
    }

    private fun commitJson(
        id: String,
        committedAt: String,
    ) = """{"id": "$id", "short_id": "${id.take(7)}", "title": "커밋", "author_name": "플랫폼", "committed_date": "$committedAt"}"""

    private fun expectDiff(
        sha: String,
        vararg entries: String,
    ) {
        server
            .expect(requestTo("$PROJECT/repository/commits/$sha/diff?per_page=100"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess(entries.joinToString(prefix = "[", postfix = "]"), MediaType.APPLICATION_JSON))
    }

    /** GitLab 커밋 변경 목록의 한 항목입니다. 변경 내용(diff)은 보지 않으므로 비워 둡니다. */
    private fun diffJson(
        oldPath: String,
        newPath: String,
        newFile: Boolean = false,
        renamedFile: Boolean = false,
    ) = """{"old_path": "$oldPath", "new_path": "$newPath", "new_file": $newFile, "renamed_file": $renamedFile, "diff": ""}"""

    private companion object {
        const val BASE_URL = "https://gitlab.example.com"
        const val TOKEN = "test-token"
        const val PROJECT = "$BASE_URL/api/v4/projects/group%2Fgscode-deploy-manifests"
    }
}
