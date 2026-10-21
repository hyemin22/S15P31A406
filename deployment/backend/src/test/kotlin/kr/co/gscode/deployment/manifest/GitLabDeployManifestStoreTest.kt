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
    fun `파일을 처음 만든 커밋은 경로 이력의 마지막 커밋이다`() {
        server
            .expect(requestTo("$PROJECT/repository/commits?ref_name=e2e%2Fyejun&path=apps%2Fa%2Fvalues.yaml&per_page=100"))
            .andRespond(
                withSuccess(
                    "[${commitJson("newer", "2026-10-21T11:00:00+09:00")}, ${commitJson("first", "2026-10-21T10:00:00+09:00")}]",
                    MediaType.APPLICATION_JSON,
                ),
            )
        server
            .expect(requestTo("$PROJECT/repository/commits?ref_name=e2e%2Fyejun&path=apps%2Fnone&per_page=100"))
            .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON))

        assertEquals("first", store.findCreatingCommit("apps/a/values.yaml")?.sha)
        assertNull(store.findCreatingCommit("apps/none"))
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

    private companion object {
        const val BASE_URL = "https://gitlab.example.com"
        const val TOKEN = "test-token"
        const val PROJECT = "$BASE_URL/api/v4/projects/group%2Fgscode-deploy-manifests"
    }
}
