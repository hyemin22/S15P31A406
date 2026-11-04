package kr.co.gscode.deployment.thumbnail

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.TestJwtConfiguration
import kr.co.gscode.deployment.TestcontainersConfiguration
import kr.co.gscode.deployment.argocd.FakeArgoCdConfiguration
import kr.co.gscode.deployment.gitlab.FakeGitLabConfiguration
import kr.co.gscode.deployment.jenkins.FakeJenkinsConfiguration
import kr.co.gscode.deployment.manifest.FakeDeployManifestConfiguration
import kr.co.gscode.deployment.staticfile.FakeStaticFileConfiguration
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.assertContains
import kotlin.test.assertEquals

/**
 * PROJ-13을 실제 Tomcat으로 확인합니다. MockMvc는 multipart를 직접 만들어 넘기므로, PUT의 multipart 해석과
 * 업로드 한도(spring.servlet.multipart) 초과 응답은 서버를 띄워야 확인할 수 있습니다. 설정은 [kr.co.gscode.deployment.mcp.McpApiTest]와 같아 컨텍스트를 함께 씁니다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = ["gscode.rules.refresh-interval=0s"])
@Import(
    TestcontainersConfiguration::class,
    TestJwtConfiguration::class,
    FakeGitLabConfiguration::class,
    FakeJenkinsConfiguration::class,
    FakeDeployManifestConfiguration::class,
    FakeArgoCdConfiguration::class,
    FakeStaticFileConfiguration::class,
    kr.co.gscode.deployment.rules.FakeRuleConfiguration::class,
    FakeThumbnailConfiguration::class,
    kr.co.gscode.deployment.rag.FakeRagConfiguration::class,
)
class ThumbnailUploadServerTest(
    @LocalServerPort private val port: Int,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val store: FakeThumbnailStore,
) {
    private val client = HttpClient.newHttpClient()
    private var ownerId = 0L
    private var projectId = 0L

    @BeforeEach
    fun setUp() {
        store.reset()
        ownerId =
            jdbcTemplate.queryForObject(
                "INSERT INTO member (name, sso_subject, email) VALUES ('owner', 'sso-o', 'o@example.com') RETURNING member_id",
                Long::class.java,
            )!!
        val templateId =
            jdbcTemplate.queryForObject(
                "INSERT INTO template (name, repo_url) VALUES ('frontend', 'templates/frontend') RETURNING template_id",
                Long::class.java,
            )!!
        projectId =
            jdbcTemplate.queryForObject(
                "INSERT INTO app (name, type, category, owner_id, template_id, domain) " +
                    "VALUES ('유류 재고', 'STATIC_WEBSITE', 'DASHBOARD', ?, ?, 'oil-stock') RETURNING app_id",
                Long::class.java,
                ownerId,
                templateId,
            )!!
    }

    @AfterEach
    fun cleanUp() {
        store.reset()
        listOf("app", "template", "member").forEach { jdbcTemplate.update("DELETE FROM $it") }
    }

    @Test
    fun `PUT multipart로 올린 이미지를 받는다`() {
        val response = upload(PNG)

        assertEquals(200, response.statusCode(), response.body())
        assertContains(response.body(), "/api/v1/projects/$projectId/thumbnail?v=manual-")
        assertEquals(1, store.objects.size)
    }

    @Test
    fun `업로드 한도를 넘으면 ERR-PROJ-10이다`() {
        val response = upload(PNG + ByteArray(3 * 1024 * 1024))

        assertEquals(413, response.statusCode(), response.body())
        assertContains(response.body(), "ERR-PROJ-10")
        assertEquals(0, store.objects.size)
    }

    private fun upload(bytes: ByteArray): HttpResponse<String> {
        val boundary = "gscode-test-boundary"
        val body =
            ByteArrayOutputStream().apply {
                write(
                    (
                        "--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"shot.png\"\r\n" +
                            "Content-Type: image/png\r\n\r\n"
                    ).toByteArray(),
                )
                write(bytes)
                write("\r\n--$boundary--\r\n".toByteArray())
            }
        return client.send(
            HttpRequest
                .newBuilder(URI.create("http://localhost:$port/api/v1/projects/$projectId/thumbnail"))
                .header("Authorization", TestPlatformJwts.bearer(ownerId))
                .header("Content-Type", "multipart/form-data; boundary=$boundary")
                .PUT(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )
    }

    private companion object {
        val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1)
    }
}
