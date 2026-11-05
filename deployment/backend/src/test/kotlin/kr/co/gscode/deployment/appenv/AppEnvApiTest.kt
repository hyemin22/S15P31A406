package kr.co.gscode.deployment.appenv

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.argocd.FakeArgoCdClient
import kr.co.gscode.deployment.gitlab.FakeGitLabClient
import kr.co.gscode.deployment.manifest.FakeDeployManifestStore
import kr.co.gscode.deployment.staticfile.FakeStaticFileStore
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MockMvcResultMatchersDsl
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.put
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 앱 환경 변수·비밀정보(ENV-01~04) 통합 테스트입니다. 값은 [FakeAppEnvStore], 배포 정의는 [FakeDeployManifestStore]로 확인합니다.
 * 저장소·배포 정의 실패 때 상태를 보려고 테스트 트랜잭션을 쓰지 않고, 끝나면 데이터를 지웁니다.
 */
@IntegrationTest
@ExtendWith(OutputCaptureExtension::class)
class AppEnvApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val appEnv: FakeAppEnvStore,
    @Autowired private val manifests: FakeDeployManifestStore,
    @Autowired private val argoCd: FakeArgoCdClient,
    @Autowired private val staticFiles: FakeStaticFileStore,
    @Autowired private val gitLab: FakeGitLabClient,
) {
    private var ownerId = 0L
    private var otherId = 0L
    private var adminId = 0L
    private var templateId = 0L
    private var projectId = 0L
    private var staticProjectId = 0L
    private val releaseFile: String
        get() = "apps/weather-$projectId/releases/$projectId-a/values.yaml"

    @BeforeEach
    fun setUp() {
        appEnv.reset()
        manifests.reset()
        argoCd.reset()
        staticFiles.reset()
        gitLab.reset()
        manifests.enabled = true
        ownerId = insertMember("owner", "DEVELOPER")
        otherId = insertMember("other", "DEVELOPER")
        adminId = insertMember("admin", "ADMIN")
        templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
        projectId = insertApp("weather", "FE_BE")
        staticProjectId = insertApp("sales", "STATIC_WEBSITE")
        // 개발 주소에 떠 있는 release 하나
        manifests.files["apps/weather-$projectId/routing.yaml"] = "dev:\n  release: $projectId-a\n"
        manifests.files[releaseFile] =
            "release: $projectId-a\nnamespace: app-$projectId\nimage: registry/apps/weather@sha256:${"a".repeat(64)}\n"
    }

    @AfterEach
    fun cleanUp() {
        appEnv.reset()
        manifests.reset()
        argoCd.reset()
        staticFiles.reset()
        gitLab.reset()
        jdbcTemplate.execute("TRUNCATE lifecycle_event")
        listOf("app_db_recovery", "publish_request", "app", "template", "member").forEach {
            jdbcTemplate.update("DELETE FROM $it")
        }
    }

    @Test
    fun `중단 중 변수 변경은 실제로 재시작한 환경을 없다고 돌려주고 정리 중 변경은 거절한다`() {
        jdbcTemplate.update("UPDATE app SET status='STOPPED' WHERE app_id=?", projectId)
        manifests.files[releaseFile] = checkNotNull(manifests.files[releaseFile]) + "replicas: 0\n"
        patch(ownerId, """{"variables":[{"key":"MODE","value":"test"}]}""").andExpect {
            status { isOk() }
            jsonPath("$.data.runningEnvs.length()") { value(0) }
        }
        jdbcTemplate.update("INSERT INTO lifecycle_event(app_id,event_type) VALUES (?,'RESTART_STARTED')", projectId)
        try {
            patch(ownerId, """{"variables":[{"key":"MODE","value":"other"}]}""").andExpect { status { isConflict() } }
        } finally {
            jdbcTemplate.execute("TRUNCATE lifecycle_event")
        }
    }

    @Test
    fun `담당 현업자가 등록하면 비밀정보 값은 가려 돌려주고 떠 있는 release에 이름과 버전만 커밋한다`(output: CapturedOutput) {
        patch(
            ownerId,
            """{"variables": [
                {"key": "WEATHER_API_KEY", "value": "k-secret-123", "secret": true},
                {"key": "API_BASE_URL", "value": "https://api.example.com", "secret": false}
            ]}""",
        ).andExpect {
            status { isOk() }
            jsonPath("$.data.projectId") { value(projectId) }
            jsonPath("$.data.variables[0].key") { value("API_BASE_URL") }
            jsonPath("$.data.variables[0].value") { value("https://api.example.com") }
            jsonPath("$.data.variables[0].secret") { value(false) }
            jsonPath("$.data.variables[1].key") { value("WEATHER_API_KEY") }
            jsonPath("$.data.variables[1].value") { value(null) }
            jsonPath("$.data.variables[1].secret") { value(true) }
            jsonPath("$.data.runningEnvs[0]") { value("DEV") }
            jsonPath("$.data.maxVariables") { value(50) }
            jsonPath("$.data.maxValueBytes") { value(4096) }
        }

        assertEquals("k-secret-123", appEnv.values[projectId]!!["WEATHER_API_KEY"]!!.value)
        val version = AppEnvRelease.of(appEnv.list(projectId))!!.version
        assertEquals(
            "release: $projectId-a\nnamespace: app-$projectId\nimage: registry/apps/weather@sha256:${"a".repeat(64)}\n" +
                "envKeys: API_BASE_URL,WEATHER_API_KEY\nenvVersion: $version\n",
            manifests.files[releaseFile],
        )
        assertEquals("deploy: weather-$projectId 환경 변수 반영 $version", manifests.commits.single().message)

        // 다시 읽어도 비밀정보 값은 나오지 않고, 값은 배포 정의와 로그 어디에도 없습니다.
        get(ownerId).andExpect {
            status { isOk() }
            jsonPath("$.data.variables[1].value") { value(null) }
        }
        assertTrue(manifests.files.values.none { it.contains("k-secret-123") || it.contains("api.example.com") })
        assertFalse(output.all.contains("k-secret-123"), "로그에 비밀정보 값이 남았습니다.")
        assertFalse(output.all.contains("https://api.example.com"), "로그에 값이 남았습니다.")
        assertTrue(output.all.contains("앱 환경 변수를 바꿨습니다."))
    }

    @Test
    fun `수정하면 버전이 바뀌고 삭제하면 저장소에서 지운다`() {
        patch(ownerId, """{"variables": [{"key": "A_URL", "value": "1"}, {"key": "B_KEY", "value": "x", "secret": true}]}""")
            .andExpect { status { isOk() } }
        val first = manifests.files[releaseFile]!!

        patch(ownerId, """{"variables": [{"key": "A_URL", "value": "2"}]}""").andExpect { status { isOk() } }
        val second = manifests.files[releaseFile]!!
        assertTrue(first != second && second.contains("envKeys: A_URL,B_KEY"))

        patch(ownerId, """{"variables": [{"key": "B_KEY", "delete": true}, {"key": "NOT_THERE", "delete": true}]}""").andExpect {
            status { isOk() }
            jsonPath("$.data.variables.length()") { value(1) }
        }
        assertEquals(setOf("A_URL"), appEnv.values[projectId]!!.keys)
        assertTrue(manifests.files[releaseFile]!!.contains("envKeys: A_URL\n"))

        patch(ownerId, """{"variables": [{"key": "A_URL", "delete": true}]}""").andExpect { status { isOk() } }
        assertFalse(manifests.files[releaseFile]!!.contains("env"))
    }

    @Test
    fun `관리자는 가린 목록만 보고 바꾸지 못하며 다른 현업자는 보지도 못한다`() {
        appEnv.put(projectId, "WEATHER_API_KEY", "k-secret-123", secret = true)

        get(adminId).andExpect {
            status { isOk() }
            jsonPath("$.data.variables[0].value") { value(null) }
        }
        patch(adminId, """{"variables": [{"key": "A_URL", "value": "1"}]}""").andExpect { error(403, "ERR-COMMON-03") }
        put(adminId, "A_URL", "1").andExpect { error(403, "ERR-COMMON-03") }
        delete(adminId, "WEATHER_API_KEY").andExpect { error(403, "ERR-COMMON-03") }

        get(otherId).andExpect { error(403, "ERR-COMMON-03") }
        patch(otherId, """{"variables": [{"key": "A_URL", "value": "1"}]}""").andExpect { error(403, "ERR-COMMON-03") }
        mockMvc.get("/api/v1/projects/$projectId/env").andExpect { status { isUnauthorized() } }
        get(ownerId, 999_999).andExpect { error(404, "ERR-PROJ-01") }
        assertEquals(setOf("WEATHER_API_KEY"), appEnv.values[projectId]!!.keys)
        assertTrue(manifests.commits.isEmpty())
    }

    @Test
    fun `이름·값이 규칙에 맞지 않으면 필드별 이유를 돌려주고 아무것도 쓰지 않는다`(output: CapturedOutput) {
        patch(
            ownerId,
            """{"variables": [
                {"key": "api_key", "value": "x"},
                {"key": "GSCODE_TOKEN", "value": "x"},
                {"key": "PORT", "value": "x"},
                {"key": "EMPTY", "value": ""},
                {"key": "LARGE", "value": "${"a".repeat(4097)}"},
                {"key": "DUP", "value": "k-secret-123"},
                {"key": "DUP", "value": "y"}
            ]}""",
        ).andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[0].field") { value("variables[0].key") }
            jsonPath("$.error.fields[1].field") { value("variables[1].key") }
            jsonPath("$.error.fields[1].reason") { value("GSCODE_로 시작하는 이름은 플랫폼이 쓰므로 등록할 수 없습니다.") }
            jsonPath("$.error.fields[2].field") { value("variables[2].key") }
            jsonPath("$.error.fields[3].field") { value("variables[3].value") }
            jsonPath("$.error.fields[4].field") { value("variables[4].value") }
            jsonPath("$.error.fields[5].field") { value("variables") }
        }
        patch(ownerId, """{"variables": []}""").andExpect { error(400, "ERR-COMMON-01") }
        patch(ownerId, """{"variables": [{"key": "A_URL"}]}""").andExpect { error(400, "ERR-COMMON-01") }

        assertNull(appEnv.values[projectId])
        assertTrue(manifests.commits.isEmpty())
        assertFalse(output.all.contains("k-secret-123"))
    }

    @Test
    fun `앱마다 50개를 넘게 등록할 수 없다`() {
        repeat(50) { appEnv.put(projectId, "KEY_$it", "v", secret = false) }

        patch(ownerId, """{"variables": [{"key": "ONE_MORE", "value": "v"}]}""").andExpect { error(409, "ERR-ENV-02") }
        put(ownerId, "ONE_MORE", "v").andExpect { error(409, "ERR-ENV-02") }
        // 하나를 지우면서 더하거나 있는 값을 고치는 것은 됩니다.
        patch(ownerId, """{"variables": [{"key": "KEY_0", "delete": true}, {"key": "ONE_MORE", "value": "v"}]}""")
            .andExpect { status { isOk() } }
        put(ownerId, "KEY_1", "w").andExpect { status { isOk() } }
    }

    @Test
    fun `정적 앱은 환경 변수를 쓸 수 없다`() {
        get(ownerId, staticProjectId).andExpect { error(409, "ERR-ENV-01") }
        patch(ownerId, """{"variables": [{"key": "A_URL", "value": "1"}]}""", staticProjectId).andExpect { error(409, "ERR-ENV-01") }
        put(ownerId, "A_URL", "1", staticProjectId).andExpect { error(409, "ERR-ENV-01") }
        assertNull(appEnv.values[staticProjectId])
    }

    @Test
    fun `저장소 설정이 없으면 ERR-ENV-04다`() {
        appEnv.enabled = false

        get(ownerId).andExpect { error(503, "ERR-ENV-04") }
        patch(ownerId, """{"variables": [{"key": "A_URL", "value": "1"}]}""").andExpect { error(503, "ERR-ENV-04") }
    }

    @Test
    fun `AI 도구용 ENV-03은 일반 값만 받고 비밀정보로 보이거나 이미 비밀정보인 변수는 거절한다`(output: CapturedOutput) {
        put(ownerId, "API_BASE_URL", "https://api.example.com").andExpect {
            status { isOk() }
            jsonPath("$.data.variables[0].secret") { value(false) }
        }
        assertFalse(appEnv.values[projectId]!!["API_BASE_URL"]!!.secret)

        put(ownerId, "OPENAI_API_KEY", "sk-secret-123").andExpect { error(400, "ERR-ENV-03") }
        appEnv.put(projectId, "WEATHER", "k-secret-123", secret = true)
        put(ownerId, "WEATHER", "plain").andExpect { error(400, "ERR-ENV-03") }
        assertTrue(appEnv.values[projectId]!!["WEATHER"]!!.secret)

        put(ownerId, "bad-key", "x").andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[0].field") { value("key") }
        }
        assertFalse(output.all.contains("sk-secret-123"))
    }

    @Test
    fun `ENV-04는 변수 하나를 지우고 없는 이름이어도 성공한다`() {
        appEnv.put(projectId, "A_URL", "1", secret = false)
        appEnv.put(projectId, "B_KEY", "x", secret = true)

        delete(ownerId, "B_KEY").andExpect {
            status { isOk() }
            jsonPath("$.data.variables.length()") { value(1) }
        }
        assertEquals(setOf("A_URL"), appEnv.values[projectId]!!.keys)
        val commits = manifests.commits.size

        delete(ownerId, "B_KEY").andExpect { status { isOk() } }
        assertEquals(commits, manifests.commits.size)
    }

    @Test
    fun `배포 정의 커밋에 실패하면 502이고 지울 변수는 남겨 둔다`() {
        appEnv.put(projectId, "B_KEY", "x", secret = true)
        manifests.files[releaseFile] = manifests.files[releaseFile] + "envKeys: B_KEY\nenvVersion: v0123456789ab\n"
        manifests.failOnCommit = true

        patch(ownerId, """{"variables": [{"key": "B_KEY", "delete": true}]}""").andExpect { error(502, "ERR-COMMON-07") }

        assertEquals(setOf("B_KEY"), appEnv.values[projectId]!!.keys)
    }

    @Test
    fun `프로젝트를 삭제하면 환경 변수도 지운다`() {
        appEnv.put(projectId, "B_KEY", "x", secret = true)
        appEnv.put(staticProjectId + 1000, "OTHER", "x", secret = false)

        mockMvc
            .delete("/api/v1/projects/$projectId") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId)) }
            .andExpect { status { isNoContent() } }

        assertTrue(appEnv.values[projectId].isNullOrEmpty())
        assertEquals(setOf("OTHER"), appEnv.values[staticProjectId + 1000]!!.keys)
    }

    private fun get(
        memberId: Long,
        id: Long = projectId,
    ): ResultActionsDsl = mockMvc.get("/api/v1/projects/$id/env") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId)) }

    private fun patch(
        memberId: Long,
        body: String,
        id: Long = projectId,
    ): ResultActionsDsl =
        mockMvc.patch("/api/v1/projects/$id/env") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId))
            contentType = MediaType.APPLICATION_JSON
            content = body
        }

    private fun put(
        memberId: Long,
        key: String,
        value: String,
        id: Long = projectId,
    ): ResultActionsDsl =
        mockMvc.put("/api/v1/projects/$id/env/$key") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId))
            contentType = MediaType.APPLICATION_JSON
            content = """{"value": "$value"}"""
        }

    private fun delete(
        memberId: Long,
        key: String,
    ): ResultActionsDsl =
        mockMvc.delete("/api/v1/projects/$projectId/env/$key") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId)) }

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

    private fun insertApp(
        domain: String,
        type: String,
    ): Long =
        queryForId(
            """
            INSERT INTO app (name, type, category, owner_id, template_id, domain, status)
            VALUES ('$domain', '$type', 'DASHBOARD', $ownerId, $templateId, '$domain', 'DEVELOPING')
            RETURNING app_id
            """.trimIndent(),
        )

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))
}
