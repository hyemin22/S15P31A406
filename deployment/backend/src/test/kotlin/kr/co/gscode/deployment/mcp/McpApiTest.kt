package kr.co.gscode.deployment.mcp

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.TestJwtConfiguration
import kr.co.gscode.deployment.TestcontainersConfiguration
import kr.co.gscode.deployment.appenv.FakeAppEnvConfiguration
import kr.co.gscode.deployment.appenv.FakeAppEnvStore
import kr.co.gscode.deployment.applog.AppLogLevel
import kr.co.gscode.deployment.applog.FakeAppLogClient
import kr.co.gscode.deployment.applog.FakeAppLogConfiguration
import kr.co.gscode.deployment.applog.OpsAppLogLine
import kr.co.gscode.deployment.argocd.FakeArgoCdConfiguration
import kr.co.gscode.deployment.gitlab.FakeGitLabClient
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
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.web.client.RestClient
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.OffsetDateTime
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * MCP 서버(`/mcp`) 통합 테스트입니다. 도구가 같은 API를 HTTP로 부르는지 보려고 실제 포트로 띄웁니다.
 * GitLab·Jenkins 등은 다른 통합 테스트와 같은 가짜를 쓰고, 끝나면 데이터를 지웁니다.
 * 규칙 저장소를 바꾼 뒤 바로 읽도록 현재 규칙 버전은 캐시하지 않습니다.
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
class McpApiTest(
    @LocalServerPort private val port: Int,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val gitLab: FakeGitLabClient,
    @Autowired private val rules: kr.co.gscode.deployment.rules.FakeRuleStore,
    @Autowired private val appLogs: FakeAppLogClient,
    @Autowired private val appEnv: FakeAppEnvStore,
) {
    private val client = RestClient.create()
    private var ownerId = 0L
    private var otherId = 0L
    private var templateId = 0L

    @BeforeEach
    fun setUp() {
        gitLab.reset()
        gitLab.addProject("templates/frontend")
        ownerId = insertMember("owner")
        otherId = insertMember("other")
        templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('frontend', 'templates/frontend') RETURNING template_id")
    }

    @AfterEach
    fun cleanUp() {
        gitLab.reset()
        rules.reset()
        appLogs.reset()
        appEnv.reset()
        listOf(
            "app_favorite",
            "publish_request_access_member",
            "publish_request_access_department",
            "publish_request_data_source",
            "publish_request",
            "app_data_source",
            "data_source",
            "app",
            "template",
            "member",
        ).forEach { jdbcTemplate.update("DELETE FROM $it") }
    }

    @Test
    fun `토큰이 없으면 401과 함께 보호 자원 메타데이터 주소를 알린다`() {
        val (status, challenge) =
            client.post().uri(mcpUrl()).contentType(MediaType.APPLICATION_JSON).body(rpc("ping")).exchange { _, r ->
                r.statusCode.value() to r.headers.getFirst(HttpHeaders.WWW_AUTHENTICATE)
            }
        assertEquals(401, status)
        assertEquals("""Bearer resource_metadata="https://deploy.test.gscode/.well-known/oauth-protected-resource/mcp"""", challenge)
    }

    @Test
    fun `보호 자원 메타데이터는 MCP 자원과 인증 서버를 알린다`() {
        val metadata =
            jsonMapper.readTree(
                client
                    .get()
                    .uri("http://localhost:$port/.well-known/oauth-protected-resource/mcp")
                    .retrieve()
                    .body(String::class.java),
            )

        assertEquals(MCP_RESOURCE, metadata.path("resource").asString())
        assertEquals(listOf("https://auth.test.gscode"), metadata.path("authorization_servers").values().map { it.asString() })
        assertEquals(listOf("mcp"), metadata.path("scopes_supported").values().map { it.asString() })
        assertFalse(metadata.path("tls_client_certificate_bound_access_tokens").asBoolean())
    }

    @Test
    fun `MCP 연결 토큰으로 도구를 부르고, 연결마다 1분 호출 수를 제한한다`() {
        val connection = "Bearer " + TestPlatformJwts.accessToken(ownerId) { audience(listOf(MCP_RESOURCE)) }

        // 도구는 같은 토큰으로 /api/v1을 부르므로 배포 플랫폼 API도 이 대상의 토큰을 받습니다. 내부 호출은 세지 않습니다.
        val templates = call("tools/call", """{"name": "list_templates", "arguments": {}}""", bearer = connection).path("result")
        assertFalse(templates.path("isError").asBoolean(), templates.toString())

        // 테스트 프로필의 한도는 1분에 5번입니다.
        repeat(4) {
            assertFalse(
                call(
                    "tools/call",
                    """{"name":"list_templates","arguments":{}}""",
                    bearer = connection,
                ).path("result").path("isError").asBoolean(),
            )
        }
        // 기본 클라이언트(Apache HttpClient)는 429를 Retry-After만큼 기다렸다 다시 보내므로, 다시 보내지 않는 JDK 클라이언트로 확인합니다.
        val limited = call("tools/call", """{"name":"list_templates","arguments":{}}""", bearer = connection).path("result")
        assertTrue(limited.path("isError").asBoolean())
        assertEquals(
            "ERR-MCP-01",
            limited
                .path("structuredContent")
                .path("error")
                .path("code")
                .asString(),
        )
        assertTrue(
            limited
                .path("structuredContent")
                .path("error")
                .path("retryAfterSeconds")
                .asInt() in 1..60,
        )
        assertEquals(200, status(connection))

        // 다른 연결은 따로 셉니다.
        assertEquals(200, status(TestPlatformJwts.bearer(ownerId)))
    }

    @Test
    fun `초기화하면 요청한 프로토콜 버전과 서버 정보를 돌려주고 알림은 202로 받는다`() {
        val result =
            call("initialize", """{"protocolVersion": "2025-03-26", "capabilities": {}, "clientInfo": {"name": "test", "version": "1"}}""")
        assertEquals("2025-03-26", result.path("result").path("protocolVersion").asString())
        assertEquals(
            "gscode",
            result
                .path("result")
                .path("serverInfo")
                .path("name")
                .asString(),
        )
        assertFalse(
            result
                .path("result")
                .path("capabilities")
                .path("tools")
                .isMissingNode,
        )

        val status =
            client
                .post()
                .uri(mcpUrl())
                .header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId))
                .header(HttpHeaders.ACCEPT, "application/json, text/event-stream")
                .contentType(MediaType.APPLICATION_JSON)
                .body("""{"jsonrpc": "2.0", "method": "notifications/initialized"}""")
                .exchange { _, r -> r.statusCode.value() }
        assertEquals(202, status)
    }

    @Test
    fun `현업자 API를 도구로 보여 주고 관리자·승인자 API는 보여 주지 않는다`() {
        val tools = call("tools/list").path("result").path("tools").values()
        val names = tools.map { it.path("name").asString() }.toSet()

        assertEquals(EXPECTED_TOOLS, names)
        val create = tools.single { it.path("name").asString() == "create_project" }
        val schema = create.path("inputSchema")
        // type은 템플릿이 정하므로 생략할 수 있습니다(S15P31A406-340).
        assertEquals(
            setOf("name", "domain", "category", "templateId"),
            schema
                .path("required")
                .values()
                .map { it.asString() }
                .toSet(),
        )
        assertEquals(
            "integer",
            schema
                .path("properties")
                .path("templateId")
                .path("type")
                .asString(),
        )
        assertTrue(
            schema
                .path("properties")
                .path("type")
                .path("description")
                .asString()
                .contains("fullstack → FE_BE"),
        )
        assertEquals(
            listOf("DASHBOARD", "ETC"),
            schema
                .path("properties")
                .path("category")
                .path("enum")
                .values()
                .map { it.asString() },
        )
        assertEquals(
            "array",
            schema
                .path("properties")
                .path("dataSourceIds")
                .path("type")
                .asString(),
        )
        val list = tools.single { it.path("name").asString() == "list_projects" }
        assertEquals(
            "array",
            list
                .path("inputSchema")
                .path("properties")
                .path("status")
                .path("type")
                .asString(),
        )
        assertTrue(list.path("annotations").path("readOnlyHint").asBoolean())
        assertTrue(
            tools
                .single { it.path("name").asString() == "request_dev_deploy" }
                .path("annotations")
                .path("destructiveHint")
                .asBoolean(),
        )
        val release = tools.single { it.path("name").asString() == "request_release_deploy" }
        assertTrue(
            release
                .path("_meta")
                .path("anthropic/requiresUserInteraction")
                .asBoolean(),
        )
        // 롤백은 데이터가 사라질 수 있어 사용자 확인을 받게 하고, 앱 DB를 쓰는 앱의 확인 값은 선택 입력입니다(S15P31A406-351).
        val rollback = tools.single { it.path("name").asString() == "rollback_project" }
        assertTrue(rollback.path("annotations").path("destructiveHint").asBoolean())
        assertTrue(rollback.path("_meta").path("anthropic/requiresUserInteraction").asBoolean())
        val rollbackSchema = rollback.path("inputSchema")
        assertEquals(
            setOf("projectId", "targetVersion"),
            rollbackSchema
                .path("required")
                .values()
                .map { it.asString() }
                .toSet(),
        )
        assertEquals(
            "boolean",
            rollbackSchema
                .path("properties")
                .path("confirmDataLoss")
                .path("type")
                .asString(),
        )
        assertTrue(
            tools
                .single { it.path("name").asString() == "list_rollback_versions" }
                .path("annotations")
                .path("readOnlyHint")
                .asBoolean(),
        )
        // 공개 범위는 REST와 같은 모양의 필수 객체이고, 안의 필드도 도구 스키마로 알려 줍니다(S15P31A406-418).
        val releaseSchema = release.path("inputSchema")
        assertTrue(releaseSchema.path("required").values().any { it.asString() == "accessScope" })
        val accessScope = releaseSchema.path("properties").path("accessScope")
        assertEquals("object", accessScope.path("type").asString())
        assertTrue(accessScope.path("description").asString().contains("find_member"))
        assertEquals(setOf("companyWide", "departments", "memberIds"), accessScope.path("properties").propertyNames().toSet())
        assertEquals(
            "boolean",
            accessScope
                .path("properties")
                .path("companyWide")
                .path("type")
                .asString(),
        )
        assertEquals(
            "integer",
            accessScope
                .path("properties")
                .path("memberIds")
                .path("items")
                .path("type")
                .asString(),
        )
        assertEquals(
            setOf("name", "employeeNo"),
            tools
                .single { it.path("name").asString() == "find_member" }
                .path("inputSchema")
                .path("required")
                .values()
                .map { it.asString() }
                .toSet(),
        )
        assertTrue(
            tools
                .single { it.path("name").asString() == "list_departments" }
                .path("annotations")
                .path("readOnlyHint")
                .asBoolean(),
        )
    }

    @Test
    fun `도구는 같은 API를 같은 권한으로 부른다`() {
        val check = tool("check_project_name", """{"domain": "oil-stock"}""")
        assertFalse(check.path("isError").asBoolean())
        assertTrue(
            check
                .path("structuredContent")
                .path("data")
                .path("available")
                .asBoolean(),
        )

        val created =
            tool(
                "create_project",
                """{"name": "유류 재고", "domain": "oil-stock", "type": "STATIC_WEBSITE", "category": "DASHBOARD", "templateId": $templateId}""",
            )
        assertFalse(created.path("isError").asBoolean(), created.toString())
        val projectId =
            created
                .path("structuredContent")
                .path("data")
                .path("projectId")
                .asLong()
        assertTrue(
            created
                .path("content")
                .values()
                .first()
                .path("text")
                .asString()
                .contains("oil-stock"),
        )

        val listed = tool("list_projects", """{"keyword": "유류", "status": ["DEVELOPING", "OPERATING"]}""")
        assertEquals(
            projectId,
            listed
                .path("structuredContent")
                .path("data")
                .values()
                .single()
                .path("projectId")
                .asLong(),
        )

        tool("update_project", """{"projectId": $projectId, "name": "유류 재고 현황", "description": "재고"}""")
        assertEquals(
            "유류 재고 현황",
            tool("get_project", """{"projectId": $projectId}""")
                .path("structuredContent")
                .path("data")
                .path("name")
                .asString(),
        )

        // 다른 회원의 프로젝트는 API와 똑같이 403입니다.
        val forbidden = tool("update_project", """{"projectId": $projectId, "name": "남의 앱"}""", asMember = otherId)
        assertTrue(forbidden.path("isError").asBoolean())
        assertTrue(
            forbidden
                .path("content")
                .values()
                .first()
                .path("text")
                .asString()
                .startsWith("ERR-COMMON-03"),
        )
    }

    @Test
    fun `공개 범위 밖 사용자에게는 앱 목록·비슷한 앱·상세·즐겨찾기 도구에서도 앱이 보이지 않는다`() {
        jdbcTemplate.update(
            """
            INSERT INTO app (name, type, category, owner_id, template_id, domain, status)
            VALUES ('유류 재고', 'FE_ONLY', 'DASHBOARD', ?, ?, 'oil-stock', 'OPERATING')
            """.trimIndent(),
            ownerId,
            templateId,
        )
        val projectId = queryForId("SELECT app_id FROM app WHERE domain = 'oil-stock'")
        val requestId =
            queryForId(
                """
                INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status, closed_at, access_company_wide)
                VALUES ($projectId, $ownerId, 'gscode/oil-stock:1', '변경', 'APPROVED', now(), false) RETURNING publish_request_id
                """.trimIndent(),
            )
        jdbcTemplate.update("INSERT INTO app_favorite (member_id, app_id) VALUES (?, ?)", otherId, projectId)

        fun ids(result: JsonNode) =
            result
                .path("structuredContent")
                .path("data")
                .values()
                .map { it.path("projectId").asLong() }

        assertEquals(emptyList(), ids(tool("list_projects", """{"status": ["OPERATING"]}""", asMember = otherId)))
        assertEquals(emptyList(), ids(tool("search_similar_projects", """{"keyword": "유류"}""", asMember = otherId)))
        assertEquals(emptyList(), ids(tool("list_favorite_projects", "{}", asMember = otherId)))
        val detail = tool("get_project", """{"projectId": $projectId}""", asMember = otherId)
        assertTrue(detail.path("isError").asBoolean(), detail.toString())
        assertTrue(detail.toString().contains("ERR-PROJ-01"), detail.toString())
        assertTrue(tool("add_favorite_project", """{"projectId": $projectId}""", asMember = otherId).path("isError").asBoolean())

        // 담당 현업자와 범위에 든 사용자에게는 보이고, 공개 범위 종류도 함께 받습니다.
        val owned = tool("list_projects", """{"status": ["OPERATING"]}""")
        assertEquals(listOf(projectId), ids(owned))
        assertEquals(
            "LIMITED",
            owned
                .path("structuredContent")
                .path("data")
                .values()
                .single()
                .path("accessScope")
                .asString(),
        )
        jdbcTemplate.update("INSERT INTO publish_request_access_member VALUES (?, ?)", requestId, otherId)
        assertEquals(listOf(projectId), ids(tool("list_favorite_projects", "{}", asMember = otherId)))
        assertFalse(tool("get_project", """{"projectId": $projectId}""", asMember = otherId).path("isError").asBoolean())
    }

    @Test
    fun `공개 범위의 부서·사용자를 도구로 찾고 공개 요청에 같은 모양으로 넣는다`() {
        jdbcTemplate.update("UPDATE member SET department = '재무팀-mcp', employee_no = 'MCP001' WHERE member_id = ?", otherId)
        jdbcTemplate.update(
            """
            INSERT INTO app (name, type, category, owner_id, template_id, domain, develop_image_name)
            VALUES ('유류 재고', 'FE_ONLY', 'DASHBOARD', ?, ?, 'oil-stock', 'gscode/oil-stock:12')
            """.trimIndent(),
            ownerId,
            templateId,
        )
        val projectId = queryForId("SELECT app_id FROM app WHERE domain = 'oil-stock'")

        val departments = tool("list_departments", "{}")
        assertFalse(departments.path("isError").asBoolean(), departments.toString())
        assertTrue(
            departments
                .path("structuredContent")
                .path("data")
                .values()
                .any { it.path("department").asString() == "재무팀-mcp" && it.propertyNames().toSet() == setOf("department") },
        )
        // 포털·REST와 같은 규칙입니다. 이름과 사번이 모두 맞아야 찾고, 이메일은 주지 않습니다(S15P31A406-428).
        val found = tool("find_member", """{"name": " other ", "employeeNo": "mcp001"}""")
        assertFalse(found.path("isError").asBoolean(), found.toString())
        val data = found.path("structuredContent").path("data")
        assertTrue(data.path("found").asBoolean())
        assertEquals(otherId, data.path("member").path("memberId").asLong())
        assertEquals("재무팀-mcp", data.path("member").path("department").asString())
        assertEquals(setOf("memberId", "name", "department"), data.path("member").propertyNames().toSet())
        listOf(
            """{"name": "oth", "employeeNo": "MCP001"}""",
            """{"name": "other", "employeeNo": "MCP00"}""",
            """{"name": "재무팀-mcp", "employeeNo": "MCP001"}""",
        ).forEach { arguments ->
            val missed = tool("find_member", arguments)
            assertFalse(missed.path("isError").asBoolean(), missed.toString())
            assertFalse(
                missed
                    .path("structuredContent")
                    .path("data")
                    .path("found")
                    .asBoolean(),
            )
        }

        val missing =
            tool("request_release_deploy", """{"projectId": $projectId, "imageName": "gscode/oil-stock:12", "changeLog": "첫 공개"}""")
        assertTrue(missing.path("isError").asBoolean())
        assertTrue(missing.toString().contains("accessScope"))

        val requested =
            tool(
                "request_release_deploy",
                """
                {"projectId": $projectId, "imageName": "gscode/oil-stock:12", "changeLog": "첫 공개",
                 "accessScope": {"companyWide": false, "departments": ["재무팀-mcp"], "memberIds": [$otherId]}}
                """.trimIndent(),
            )
        assertFalse(requested.path("isError").asBoolean(), requested.toString())
        val scope = requested.path("structuredContent").path("data").path("accessScope")
        assertFalse(scope.path("companyWide").asBoolean())
        assertEquals(listOf("재무팀-mcp"), scope.path("departments").values().map { it.asString() })
        assertEquals(listOf(otherId), scope.path("members").values().map { it.path("memberId").asLong() })
    }

    @Test
    fun `API 오류와 잘못된 입력은 도구 오류로, 모르는 도구와 메서드는 JSON-RPC 오류로 알린다`() {
        val notFound = tool("get_project", """{"projectId": 999999}""")
        assertTrue(notFound.path("isError").asBoolean())
        assertTrue(
            notFound
                .path("content")
                .values()
                .first()
                .path("text")
                .asString()
                .startsWith("ERR-PROJ-01"),
        )

        assertTrue(
            tool("get_project", "{}")
                .path("content")
                .values()
                .first()
                .path("text")
                .asString()
                .contains("projectId"),
        )
        assertTrue(tool("get_project", """{"projectId": 1, "extra": 1}""").path("isError").asBoolean())
        assertTrue(
            tool("get_project", "{}")
                .path("structuredContent")
                .path("error")
                .path("hint")
                .asString()
                .isNotBlank(),
        )

        assertEquals(
            -32602,
            call("tools/call", """{"name": "approve_publish_request", "arguments": {}}""").path("error").path("code").asInt(),
        )

        // SDK는 모르는 메서드에 500을 주는데, 본문에 예외·스택 트레이스를 싣지 않고 JSON-RPC 내부 오류 하나로 바꿉니다.
        val (status, body) =
            client
                .post()
                .uri(mcpUrl())
                .header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId))
                .header(HttpHeaders.ACCEPT, "application/json, text/event-stream")
                .contentType(MediaType.APPLICATION_JSON)
                .body(rpc("unknown/method"))
                .exchange { _, r -> r.statusCode.value() to r.bodyTo(String::class.java).orEmpty() }
        assertEquals(500, status)
        assertEquals(
            -32603,
            jsonMapper
                .readTree(body)
                .path("error")
                .path("code")
                .asInt(),
        )
        assertFalse(body.contains("stackTrace"))
    }

    @Test
    fun `서버가 먼저 보내는 스트림은 열지 않는다`() {
        val status =
            client
                .get()
                .uri(mcpUrl())
                .header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId))
                .exchange { _, r -> r.statusCode.value() }
        assertEquals(405, status)
    }

    @Test
    fun `취약점이 많은 보안 검사 결과도 목록과 세부 도구로 나눠 응답 상한 안에서 자르지 않고 준다`() {
        // 운영에서 ERR-MCP-03이 난 결과보다 큰, 담을 수 있는 최대 200건이고 이름·버전·제목·설명이 긴 결과입니다(S15P31A406-521).
        val findings =
            (1..200).map { i ->
                val sharedId = if (i <= 3) "CVE-2026-90000" else "CVE-2026-${90000 + i}"
                val severity = if (i <= 30) "HIGH" else "MEDIUM"
                mapOf(
                    "id" to sharedId,
                    "severity" to severity,
                    "target" to "registry.example.com/apps/station-insight-29@sha256:${"a".repeat(64)} (ubuntu 24.04)",
                    "package" to "com.fasterxml.jackson.core:jackson-databind-module-$i",
                    "installedVersion" to "2.13.4.1-ubuntu0.24.04.1",
                    "fixedVersion" to if (i % 2 == 0) "2.13.4.2-ubuntu0.24.04.1, 2.14.0-rc1" else null,
                    "title" to "jackson-databind: 깊게 중첩된 값을 읽을 때 자원을 지나치게 쓰는 문제 ".repeat(10).take(200),
                    "description" to "A flaw was found in the deserialization of deeply nested JSON values. ".repeat(10).take(500),
                    "blocking" to (severity == "HIGH" && i % 2 == 0),
                )
            }
        val trivy =
            jsonMapper.writeValueAsString(
                mapOf(
                    "status" to "FAIL",
                    "summary" to mapOf("CRITICAL" to 0, "HIGH" to 30, "MEDIUM" to 240, "LOW" to 4, "UNKNOWN" to 0),
                    "findings" to findings,
                ),
            )
        val projectId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain, develop_image_name)
                VALUES ('주유소 운영 인사이트', 'FE_BE', 'DASHBOARD', $ownerId, $templateId, 'station-insight', 'registry/app@sha256:1')
                RETURNING app_id
                """.trimIndent(),
            )
        val publishRequestId =
            checkNotNull(
                jdbcTemplate.queryForObject(
                    """
                    INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status, access_company_wide, trivy_result)
                    VALUES (?, ?, 'registry/app@sha256:1', '변경', 'PENDING', true, ?::jsonb) RETURNING publish_request_id
                    """.trimIndent(),
                    Long::class.java,
                    projectId,
                    ownerId,
                    trivy,
                ),
            )

        val first = tool("get_publish_security_scan", """{"publishRequestId": $publishRequestId}""")
        assertFalse(first.path("isError").asBoolean(), first.toString())
        val structured = first.path("structuredContent")
        assertTrue(structured.path("truncated").isMissingNode, "목록은 자르지 않고 쪽으로 나눠 줍니다")
        assertTrue(jsonMapper.writeValueAsBytes(first).size <= McpResponsePolicy.MAX_WIRE_BYTES)
        val result = structured.path("data").path("result")
        assertEquals(30, result.path("summary").path("HIGH").asInt())
        assertEquals(200, result.path("findingCount").asInt())
        assertEquals(15, result.path("blockingCount").asInt())
        assertTrue(result.path("hasNext").asBoolean())
        val items = result.path("items").values().toList()
        assertEquals(20, items.size)
        // 배포를 막는 15건이 먼저 옵니다.
        assertTrue(items.take(15).all { it.path("blocking").asBoolean() })
        assertFalse(items[15].path("blocking").asBoolean())
        assertTrue(items.first().path("title").isMissingNode)

        val last = tool("get_publish_security_scan", """{"publishRequestId": $publishRequestId, "page": 10, "size": 20}""")
        assertFalse(last.path("isError").asBoolean(), last.toString())
        assertFalse(
            last
                .path("structuredContent")
                .path("data")
                .path("result")
                .path("hasNext")
                .asBoolean(),
        )

        val detail =
            tool("get_publish_security_finding", """{"publishRequestId": $publishRequestId, "vulnerabilityId": "CVE-2026-90000"}""")
        assertFalse(detail.path("isError").asBoolean(), detail.toString())
        assertTrue(detail.path("structuredContent").path("truncated").isMissingNode)
        val finding = detail.path("structuredContent").path("data").path("finding")
        assertEquals(500, finding.path("description").asString().length)
        assertEquals(3, finding.path("items").size())
        assertEquals(
            "2.13.4.1-ubuntu0.24.04.1",
            finding
                .path("items")
                .get(0)
                .path("installedVersion")
                .asString(),
        )

        val missing = tool("get_publish_security_finding", """{"publishRequestId": $publishRequestId, "vulnerabilityId": "CVE-2026-1"}""")
        assertTrue(missing.path("isError").asBoolean())
        assertEquals(
            "ERR-DEP-20",
            missing
                .path("structuredContent")
                .path("error")
                .path("code")
                .asString(),
        )
    }

    @Test
    fun `데이터 소스 도구는 목록에 형식과 버킷·경로를, 상세에 데이터 모양 원문을 준다`() {
        val schema = """{"${'$'}schema": "https://json-schema.org/draft/2020-12/schema", "type": "object"}"""
        val dataSourceId =
            queryForId(
                """
                INSERT INTO data_source (target, key, permission, display_name, data_schema, data_schema_format)
                VALUES ('OBJECT_STORAGE', 'gscode-report-bucket/news/', '{READ}', '뉴스 폴더', '$schema', 'JSON_SCHEMA')
                RETURNING data_source_id
                """.trimIndent(),
            )

        val listed = tool("list_data_sources", "{}")
        assertFalse(listed.path("isError").asBoolean(), listed.toString())
        val item =
            listed
                .path("structuredContent")
                .path("data")
                .values()
                .single()
        assertEquals("gscode-report-bucket", item.path("bucket").asString())
        assertEquals("news/", item.path("path").asString())
        assertEquals("JSON_SCHEMA", item.path("dataSchemaFormat").asString())
        assertTrue(item.path("dataSchema").isMissingNode)

        val detail = tool("get_data_source", """{"dataSourceId": $dataSourceId}""")
        assertFalse(detail.path("isError").asBoolean(), detail.toString())
        val data = detail.path("structuredContent").path("data")
        assertEquals(schema, data.path("dataSchema").asString())
        assertEquals("news/", data.path("path").asString())
        assertTrue(detail.path("structuredContent").path("truncatedHint").isMissingNode)
    }

    @Test
    fun `데이터 모양 원문이 MCP 한도를 넘으면 잘렸다고 표시하고 포털에서 확인하라고 안내한다`() {
        val properties = (1..400).joinToString(",") { """"column_$it": {"type": "string", "description": "설명 $it"}""" }
        val schema = """{"${'$'}schema": "https://json-schema.org/draft/2020-12/schema", "properties": {$properties}}"""
        val dataSourceId =
            queryForId(
                """
                INSERT INTO data_source (target, key, permission, display_name, data_schema, data_schema_format)
                VALUES ('ATHENA_TABLE', 'sales.wide', '{READ}', '넓은 표', '$schema', 'JSON_SCHEMA') RETURNING data_source_id
                """.trimIndent(),
            )

        val detail = tool("get_data_source", """{"dataSourceId": $dataSourceId}""")
        assertFalse(detail.path("isError").asBoolean(), detail.toString())
        val structured = detail.path("structuredContent")
        assertTrue(structured.path("truncated").asBoolean())
        assertTrue(structured.path("truncatedHint").asString().contains("포털 데이터 소스 화면에서 전체 스키마를 확인"))
        assertTrue(
            structured
                .path("data")
                .path("dataSchema")
                .asString()
                .length < schema.length,
        )
    }

    @Test
    fun `실제 MCP 호출로 규칙 요약과 원문을 읽고 이전 플러그인이 넘기는 버전은 무시한다`() {
        val rules = tool("get_rules", """{"projectType":"frontend"}""")
        assertFalse(rules.path("isError").asBoolean(), rules.toString())
        assertTrue(
            rules
                .path("structuredContent")
                .path("data")
                .path("policySetVersion")
                .isMissingNode,
        )
        assertFalse(tool("get_rule", """{"ruleId":"G-01"}""").path("isError").asBoolean())
        val rule = tool("get_rule", """{"ruleId":"G-01","policySetVersion":"policy-v1.3"}""")
        assertFalse(rule.path("isError").asBoolean(), rule.toString())
        assertTrue(
            rule
                .path("structuredContent")
                .path("data")
                .path("remediation")
                .path("message")
                .asString()
                .isNotBlank(),
        )
    }

    @Test
    fun `규칙이 아직 올라가지 않았으면 다시 부르지 말고 관리자에게 문의하라고 알린다`() {
        rules.objects.clear()
        val result = tool("get_rules", """{"projectType":"frontend"}""")
        assertTrue(result.path("isError").asBoolean(), result.toString())
        val error = result.path("structuredContent").path("error")
        assertEquals("ERR-RULE-06", error.path("code").asString())
        assertTrue(error.path("message").asString().contains("관리자에게 문의"))
        assertTrue(error.path("hint").asString().contains("다시 부르지 말고"))
        assertFalse(error.path("retryable").asBoolean())
    }

    @Test
    fun `썸네일 자동 촬영 도구는 담당자만 부르고, 확인용 배포 없음과 연속 요청은 다시 부르지 않게 안내한다`() {
        val capture =
            call("tools/list")
                .path("result")
                .path("tools")
                .values()
                .single { it.path("name").asString() == "capture_thumbnail" }
        assertEquals(
            listOf("projectId"),
            capture
                .path("inputSchema")
                .path("required")
                .values()
                .map { it.asString() },
        )
        assertEquals(
            "integer",
            capture
                .path("inputSchema")
                .path("properties")
                .path("projectId")
                .path("type")
                .asString(),
        )
        assertTrue(capture.path("annotations").path("destructiveHint").asBoolean())
        assertFalse(capture.path("annotations").path("readOnlyHint").asBoolean())

        val projectId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain)
                VALUES ('유류 재고', 'STATIC_WEBSITE', 'DASHBOARD', $ownerId, $templateId, 'oil-stock') RETURNING app_id
                """.trimIndent(),
            )
        val notDeployed = tool("capture_thumbnail", """{"projectId": $projectId}""").path("structuredContent").path("error")
        assertEquals("ERR-PROJ-12", notDeployed.path("code").asString())
        assertTrue(notDeployed.path("hint").asString().contains("request_dev_deploy"))
        assertFalse(notDeployed.path("retryable").asBoolean())

        jdbcTemplate.update("UPDATE app SET develop_image_name = 'apps/oil-stock:dev-1' WHERE app_id = ?", projectId)
        val forbidden = tool("capture_thumbnail", """{"projectId": $projectId}""", asMember = otherId)
        assertEquals(
            "ERR-COMMON-03",
            forbidden
                .path("structuredContent")
                .path("error")
                .path("code")
                .asString(),
        )

        val accepted = tool("capture_thumbnail", """{"projectId": $projectId}""")
        assertFalse(accepted.path("isError").asBoolean(), accepted.toString())
        assertTrue(
            accepted
                .path("structuredContent")
                .path("data")
                .path("requestId")
                .asString()
                .isNotBlank(),
        )

        val tooSoon = tool("capture_thumbnail", """{"projectId": $projectId}""").path("structuredContent").path("error")
        assertEquals("ERR-PROJ-13", tooSoon.path("code").asString())
        assertTrue(tooSoon.path("hint").asString().contains("thumbnailUrl"))
        assertFalse(tooSoon.path("retryable").asBoolean())
    }

    @Test
    fun `앱 로그 도구는 담당자에게 건수와 묶은 오류를 응답 상한 안에서 주고, 정적 앱은 다시 부르지 않게 안내한다`() {
        val projectId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain, develop_image_name)
                VALUES ('매출', 'FE_BE_DB', 'DASHBOARD', $ownerId, $templateId, 'sales', 'apps/sales@sha256:abc') RETURNING app_id
                """.trimIndent(),
            )
        val at = OffsetDateTime.parse("2026-10-28T09:00:00+09:00")
        val stack = (1..30).joinToString("\n") { "Caused by: java.lang.IllegalStateException: 원인 $it " + "x".repeat(80) }
        appLogs.counts = mapOf(AppLogLevel.ERROR to 40)
        appLogs.lines =
            (1..40).map {
                OpsAppLogLine(
                    at.plusSeconds(it.toLong()),
                    AppLogLevel.ERROR,
                    "BE",
                    "kr.example.App",
                    "오류 $it",
                    stack,
                )
            }

        val result = tool("get_app_logs", """{"projectId": $projectId, "env": "DEV"}""")

        assertFalse(result.path("isError").asBoolean(), result.toString())
        val data = result.path("structuredContent").path("data")
        assertEquals(40, data.path("counts").path("ERROR").asInt())
        assertEquals("오류 40", data.path("entries")[0].path("message").asString())
        assertTrue(result.path("structuredContent").path("truncated").asBoolean())
        assertTrue(jsonMapper.writeValueAsBytes(result).size < 2 * McpResponsePolicy.MAX_WIRE_BYTES)

        val staticApp =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain, develop_image_name)
                VALUES ('정적', 'STATIC_WEBSITE', 'DASHBOARD', $ownerId, $templateId, 'static', 'static/files') RETURNING app_id
                """.trimIndent(),
            )
        val error = tool("get_app_logs", """{"projectId": $staticApp, "env": "DEV"}""").path("structuredContent").path("error")
        assertEquals("ERR-LOG-01", error.path("code").asString())
        assertFalse(error.path("retryable").asBoolean())
        assertEquals(
            "ERR-COMMON-03",
            tool("get_app_logs", """{"projectId": $projectId, "env": "DEV"}""", asMember = otherId)
                .path("structuredContent")
                .path("error")
                .path("code")
                .asString(),
        )
    }

    @Test
    fun `환경 변수 도구는 일반 값만 받고 비밀정보 값은 보여 주지도 받지도 않는다`() {
        val tools = call("tools/list").path("result").path("tools").values()
        // 비밀정보를 받는 ENV-02(PATCH)는 도구가 아니고, 일반 값 도구에는 비밀정보 여부 입력이 없습니다.
        val set = tools.single { it.path("name").asString() == "set_env_variable" }
        assertEquals(
            setOf("projectId", "key", "value"),
            set
                .path("inputSchema")
                .path("properties")
                .propertyNames()
                .toSet(),
        )
        assertTrue(
            tools
                .single { it.path("name").asString() == "delete_env_variable" }
                .path("annotations")
                .path("destructiveHint")
                .asBoolean(),
        )
        assertTrue(
            tools
                .single { it.path("name").asString() == "get_env_variables" }
                .path("annotations")
                .path("readOnlyHint")
                .asBoolean(),
        )

        val projectId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain)
                VALUES ('날씨', 'FE_BE', 'DASHBOARD', $ownerId, $templateId, 'weather') RETURNING app_id
                """.trimIndent(),
            )
        appEnv.put(projectId, "WEATHER_API_KEY", "k-secret-123", secret = true)

        val saved = tool("set_env_variable", """{"projectId": $projectId, "key": "API_BASE_URL", "value": "https://api.example.com"}""")
        assertFalse(saved.path("isError").asBoolean(), saved.toString())

        val listed = tool("get_env_variables", """{"projectId": $projectId}""")
        assertFalse(listed.toString().contains("k-secret-123"))
        assertEquals(
            listOf("API_BASE_URL", "WEATHER_API_KEY"),
            listed
                .path("structuredContent")
                .path("data")
                .path("variables")
                .values()
                .map { it.path("key").asString() },
        )

        val secretLike = tool("set_env_variable", """{"projectId": $projectId, "key": "OPENAI_API_KEY", "value": "sk-1"}""")
        assertTrue(secretLike.path("isError").asBoolean())
        assertEquals(
            "ERR-ENV-03",
            secretLike
                .path("structuredContent")
                .path("error")
                .path("code")
                .asString(),
        )
        val overwrite = tool("set_env_variable", """{"projectId": $projectId, "key": "WEATHER_API_KEY", "value": "plain"}""")
        assertEquals(
            "ERR-ENV-03",
            overwrite
                .path("structuredContent")
                .path("error")
                .path("code")
                .asString(),
        )
        assertTrue(appEnv.values[projectId]!!["WEATHER_API_KEY"]!!.secret)

        val deleted = tool("delete_env_variable", """{"projectId": $projectId, "key": "API_BASE_URL"}""")
        assertFalse(deleted.path("isError").asBoolean(), deleted.toString())
        assertEquals(setOf("WEATHER_API_KEY"), appEnv.values[projectId]!!.keys)
    }

    private fun tool(
        name: String,
        arguments: String,
        asMember: Long = ownerId,
    ): JsonNode = call("tools/call", """{"name": "$name", "arguments": $arguments}""", asMember).path("result")

    private fun call(
        method: String,
        params: String = "{}",
        asMember: Long = ownerId,
        bearer: String = TestPlatformJwts.bearer(asMember),
    ): JsonNode =
        client
            .post()
            .uri(mcpUrl())
            .header(HttpHeaders.AUTHORIZATION, bearer)
            .header(HttpHeaders.ACCEPT, "application/json, text/event-stream")
            .contentType(MediaType.APPLICATION_JSON)
            .body(rpc(method, params))
            .retrieve()
            .body(String::class.java)
            .let { jsonMapper.readTree(it) }

    private fun status(bearer: String): Int =
        client
            .post()
            .uri(mcpUrl())
            .header(HttpHeaders.AUTHORIZATION, bearer)
            .header(HttpHeaders.ACCEPT, "application/json, text/event-stream")
            .contentType(MediaType.APPLICATION_JSON)
            .body(rpc("tools/list"))
            .exchange { _, r -> r.statusCode.value() }

    private fun rpc(
        method: String,
        params: String = "{}",
    ) = """{"jsonrpc": "2.0", "id": 1, "method": "$method", "params": $params}"""

    private fun mcpUrl() = "http://localhost:$port/mcp"

    private fun insertMember(name: String): Long =
        queryForId(
            """
            INSERT INTO member (name, sso_subject, email)
            VALUES ('$name', 'sso-$name', '$name@example.com') RETURNING member_id
            """.trimIndent(),
        )

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))

    internal companion object {
        /** application-test.yaml의 gscode.mcp.resource */
        const val MCP_RESOURCE = "https://deploy.test.gscode/mcp"

        val EXPECTED_TOOLS =
            setOf(
                "list_projects",
                "check_project_name",
                "create_project",
                "get_project",
                "update_project",
                "stop_project",
                "get_my_dashboard",
                "create_repository",
                "list_branches",
                "list_templates",
                "list_data_sources",
                "get_data_source",
                "get_data_source_sample",
                "list_departments",
                "find_member",
                "request_dev_deploy",
                "request_release_deploy",
                "get_pipeline_status",
                "get_publish_request",
                "get_publish_security_scan",
                "get_publish_security_finding",
                "cancel_publish_request",
                "get_rules",
                "get_rule",
                "search_similar_projects",
                "get_failure_reason",
                "list_release_commits",
                "get_build_logs",
                "get_dev_security_scan",
                "get_dev_security_finding",
                "cancel_dev_deploy",
                "list_favorite_projects",
                "add_favorite_project",
                "remove_favorite_project",
                "capture_thumbnail",
                "get_app_logs",
                "get_env_variables",
                "set_env_variable",
                "delete_env_variable",
                "get_app_database",
                "get_app_database_tables",
                "list_rollback_versions",
                "rollback_project",
                "create_inquiry",
                "list_inquiries",
                "get_inquiry",
                "add_inquiry_reply",
                "update_inquiry",
            )
    }
}
