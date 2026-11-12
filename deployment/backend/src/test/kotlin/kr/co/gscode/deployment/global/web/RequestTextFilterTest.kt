package kr.co.gscode.deployment.global.web

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.TestJwtConfiguration
import kr.co.gscode.deployment.TestcontainersConfiguration
import kr.co.gscode.deployment.appenv.FakeAppEnvConfiguration
import kr.co.gscode.deployment.applog.FakeAppLogConfiguration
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
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.web.client.RestClient
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 요청 글자 검사(S15P31A406-577, P-02)와 MCP 오류 본문 정리(P-01) 통합 테스트입니다.
 * Tomcat의 퍼센트 디코딩과 DB까지 거쳐야 하므로 실제 포트로 띄웁니다. 설정은 [kr.co.gscode.deployment.mcp.McpApiTest]와 같아 컨텍스트를 함께 씁니다.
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
    kr.co.gscode.deployment.thumbnail.FakeThumbnailConfiguration::class,
    FakeAppLogConfiguration::class,
    FakeAppEnvConfiguration::class,
    kr.co.gscode.deployment.rag.FakeRagConfiguration::class,
)
class RequestTextFilterTest(
    @LocalServerPort private val port: Int,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val jsonMapper: JsonMapper,
) {
    private val client = RestClient.create()
    private var ownerId = 0L
    private var appId = 0L
    private var inquiryId = 0L

    @BeforeEach
    fun setUp() {
        ownerId =
            queryForId(
                "INSERT INTO member (name, sso_subject, email) VALUES ('owner', 'sso-owner', 'owner@example.com') RETURNING member_id",
            )
        val templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('frontend', 'templates/frontend') RETURNING template_id")
        appId =
            queryForId(
                """
                INSERT INTO app (name, domain, type, category, status, owner_id, template_id)
                VALUES ('유류 재고', 'oil-stock', 'STATIC_WEBSITE', 'DASHBOARD', 'OPERATING', $ownerId, $templateId) RETURNING app_id
                """.trimIndent(),
            )
        inquiryId = idOf(send(HttpMethod.POST, "/api/v1/inquiries", inquiryBody("배포가 실패합니다")), "inquiryId")
    }

    @AfterEach
    fun cleanUp() {
        listOf("inquiry_attachment", "inquiry_reply", "inquiry", "app", "template", "member").forEach {
            jdbcTemplate.update("DELETE FROM $it")
        }
    }

    @Test
    fun `쿼리의 NUL과 잘못된 퍼센트 인코딩은 500이 아니라 400과 파라미터 이름으로 알린다`() {
        // 깨진 퍼센트 인코딩(%ZZ)은 테스트 클라이언트(java.net.URI)가 보내지 못해 RequestTextTest에서 확인합니다.
        listOf("a%00b", "a%C3%28b", "%FF%FE").forEach { keyword ->
            listOf("/api/v1/inquiries", "/api/v1/projects").forEach { path ->
                val (status, body) = send(HttpMethod.GET, "$path?keyword=$keyword")
                assertEquals(400, status, "$path?keyword=$keyword $body")
                assertEquals("ERR-COMMON-01", body.path("error").path("code").asString())
                assertEquals(
                    "keyword",
                    body
                        .path("error")
                        .path("fields")
                        .path(0)
                        .path("field")
                        .asString(),
                )
            }
        }
        // 한글과 공백(+)은 그대로 찾습니다.
        assertEquals(200, send(HttpMethod.GET, "/api/v1/projects?keyword=%EC%9C%A0%EB%A5%98+a").first)
    }

    @Test
    fun `JSON 본문의 NUL은 문의·프로젝트 생성과 수정에서 400으로 거절하고 저장하지 않는다`() {
        val nul = "a\u0000b"
        listOf(
            Triple(HttpMethod.POST, "/api/v1/inquiries", inquiryBody(nul)),
            Triple(HttpMethod.PATCH, "/api/v1/inquiries/$inquiryId", inquiryBody(nul)),
            Triple(
                HttpMethod.POST,
                "/api/v1/projects",
                jsonMapper.writeValueAsString(
                    mapOf("name" to nul, "domain" to "nul-app", "type" to "STATIC_WEBSITE", "category" to "DASHBOARD", "templateId" to 1),
                ),
            ),
            Triple(HttpMethod.PATCH, "/api/v1/projects/$appId", jsonMapper.writeValueAsString(mapOf("name" to "재고", "description" to nul))),
        ).forEach { (method, path, json) ->
            val (status, body) = send(method, path, json)
            assertEquals(400, status, "$method $path $body")
            assertEquals("ERR-COMMON-01", body.path("error").path("code").asString())
            assertEquals(
                "body",
                body
                    .path("error")
                    .path("fields")
                    .path(0)
                    .path("field")
                    .asString(),
            )
        }
        assertEquals(1, count("SELECT count(*) FROM inquiry"))
        assertEquals("배포가 실패합니다", jdbcTemplate.queryForObject("SELECT title FROM inquiry", String::class.java))
        assertEquals("유류 재고", jdbcTemplate.queryForObject("SELECT name FROM app WHERE app_id = $appId", String::class.java))

        // 역슬래시 자체를 이스케이프한 `\\u0000`은 NUL이 아니므로 그대로 저장합니다.
        val (status, _) = send(HttpMethod.PATCH, "/api/v1/projects/$appId", """{"name": "유류 재고", "description": "표시 \\u0000"}""")
        assertEquals(200, status)
        assertEquals("표시 \\u0000", jdbcTemplate.queryForObject("SELECT description FROM app WHERE app_id = $appId", String::class.java))
    }

    @Test
    fun `JSON 본문의 잘못된 UTF-8은 400으로 거절한다`() {
        val json =
            """{"inquiryType":"OTHER","title":"a""".toByteArray() + byteArrayOf(0xC3.toByte(), 0x28) + """","content":"c"}""".toByteArray()
        val status =
            client
                .post()
                .uri(URI.create("http://localhost:$port/api/v1/inquiries"))
                .header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId))
                .contentType(MediaType.APPLICATION_JSON)
                .body(json)
                .exchange { _, r -> r.statusCode.value() }
        assertEquals(400, status)
    }

    @Test
    fun `MCP list_inquiries에 NUL을 넣으면 도구 오류(ERR-COMMON-01)로 알린다`() {
        val result =
            mcp("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"list_inquiries","arguments":{"keyword":"a\u0000b"}}}""")
                .let { (status, body) ->
                    assertEquals(200, status)
                    body.path("result")
                }
        assertTrue(result.path("isError").asBoolean())
        assertEquals(
            "ERR-COMMON-01",
            result
                .path("structuredContent")
                .path("error")
                .path("code")
                .asString(),
        )
    }

    @Test
    fun `MCP 전송이 읽지 못한 요청은 스택 트레이스·내부 클래스 없이 JSON-RPC 오류로 알린다`() {
        listOf(
            """{"jsonrpc":"2.0","id":1,"method":""",
            """{"jsonrpc":"2.0","id":1,"result":{}}""",
            """[1, 2]""",
        ).forEach { request ->
            val (status, text) = mcpText(request)
            assertEquals(400, status, text)
            assertFalse(text.contains("stackTrace") || text.contains("kr.co.gscode") || text.contains("io.modelcontextprotocol"), text)
            val body = jsonMapper.readTree(text)
            assertEquals("2.0", body.path("jsonrpc").asString())
            assertEquals(-32600, body.path("error").path("code").asInt())
        }
        // 형식이 맞는 JSON-RPC 오류(모르는 도구 등)는 그대로 둡니다.
        val (_, unknownTool) = mcp("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"no_such_tool","arguments":{}}}""")
        assertEquals(-32602, unknownTool.path("error").path("code").asInt())
        assertEquals(1, unknownTool.path("id").asInt())
    }

    private fun send(
        method: HttpMethod,
        pathAndQuery: String,
        json: String? = null,
    ): Pair<Int, JsonNode> =
        client
            .method(method)
            .uri(URI.create("http://localhost:$port$pathAndQuery"))
            .header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId))
            .apply { if (json != null) contentType(MediaType.APPLICATION_JSON).body(json) }
            .exchange { _, r -> r.statusCode.value() to jsonMapper.readTree(r.bodyTo(String::class.java).orEmpty().ifBlank { "{}" }) }

    private fun mcp(json: String): Pair<Int, JsonNode> = mcpText(json).let { (status, text) -> status to jsonMapper.readTree(text) }

    private fun mcpText(json: String): Pair<Int, String> =
        client
            .post()
            .uri(URI.create("http://localhost:$port/mcp"))
            .header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId))
            .header(HttpHeaders.ACCEPT, "application/json, text/event-stream")
            .contentType(MediaType.APPLICATION_JSON)
            .body(json)
            .exchange { _, r -> r.statusCode.value() to r.bodyTo(String::class.java).orEmpty() }

    private fun inquiryBody(title: String) =
        jsonMapper.writeValueAsString(mapOf("inquiryType" to "OTHER", "title" to title, "content" to "하려던 작업: 배포"))

    private fun idOf(
        response: Pair<Int, JsonNode>,
        field: String,
    ): Long {
        assertTrue(response.first in 200..299, response.second.toString())
        return response.second
            .path("data")
            .path(field)
            .asLong()
    }

    private fun count(sql: String): Int = checkNotNull(jdbcTemplate.queryForObject(sql, Int::class.java))

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))
}
