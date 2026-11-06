package kr.co.gscode.deployment.project

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.gitlab.FakeGitLabClient
import kr.co.gscode.deployment.manifest.FakeDeployManifestStore
import kr.co.gscode.deployment.staticfile.FakeStaticFileStore
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MockMvcResultMatchersDsl
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.post
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * PROJ-10 프로젝트 이관과, 저장소를 만들지 못했을 때 등록(PROJ-04)을 되돌리는지 확인하는 통합 테스트입니다.
 * 실패하면 DB가 되돌려지는지 보려고 테스트 트랜잭션을 쓰지 않고, 끝나면 데이터를 지웁니다.
 */
@IntegrationTest
@Import(ProjectDeleteApiTest.FakeEcrConfiguration::class)
@TestPropertySource(properties = ["gscode.app-cleanup.registry=123456789012.dkr.ecr.us-east-2.amazonaws.com"])
class ProjectTransferApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val manifests: FakeDeployManifestStore,
    @Autowired private val staticFiles: FakeStaticFileStore,
    @Autowired private val gitLab: FakeGitLabClient,
    @Autowired private val ecr: ProjectDeleteApiTest.FakeEcr,
) {
    private var ownerId = 0L
    private var otherId = 0L
    private var adminId = 0L
    private var frontendId = 0L
    private var fullstackId = 0L
    private var sourceId = 0L

    @BeforeEach
    fun setUp() {
        manifests.reset()
        staticFiles.reset()
        gitLab.reset()
        ecr.reset()
        manifests.enabled = true
        gitLab.addProject("templates/frontend")
        gitLab.addProject(REPO)
        ownerId = insertMember("owner", "DEVELOPER")
        otherId = insertMember("other", "DEVELOPER")
        adminId = insertMember("admin", "ADMIN")
        frontendId = queryForId("INSERT INTO template (name, repo_url) VALUES ('frontend', 'templates/frontend') RETURNING template_id")
        fullstackId = queryForId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
        sourceId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain, status, repo_url, description)
                VALUES ('유류 재고', 'STATIC_WEBSITE', 'DASHBOARD', $ownerId, $frontendId, 'oil-stock', 'OPERATING', '$REPO', '재고 현황')
                RETURNING app_id
                """.trimIndent(),
            )
        manifests.files["apps/oil-stock-$sourceId/app.yaml"] = "x"
        staticFiles.keys += "oil-stock-$sourceId/sha256-a/index.html"
    }

    @AfterEach
    fun cleanUp() {
        manifests.reset()
        staticFiles.reset()
        gitLab.reset()
        // 이관은 이전 앱의 최종 정리 기록(PURGED)을 남깁니다. 감사 기록은 지울 수 없어 TRUNCATE로 비웁니다.
        jdbcTemplate.execute("TRUNCATE lifecycle_event")
        listOf("app_db_recovery", "publish_request", "app_data_source", "app", "template", "member").forEach {
            jdbcTemplate.update("DELETE FROM $it")
        }
    }

    @Test
    fun `저장소만 두고 새 이름·도메인·배포 방식의 프로젝트로 옮기고 이전 프로젝트는 폐기한다`() {
        jdbcTemplate.update(
            "UPDATE app SET develop_image_name = ? WHERE app_id = ?",
            "$REGISTRY/apps/oil-stock-$sourceId@sha256:${"a".repeat(64)}",
            sourceId,
        )
        ecr.repositories += listOf("apps/oil-stock-$sourceId", "platform/deployment-backend")
        val result =
            transfer(ownerId, body(name = "유류 재고 관리", domain = "oil-admin", type = "FE_BE", category = "ETC", templateId = fullstackId))
                .andExpect {
                    status { isCreated() }
                    header { exists("Location") }
                    jsonPath("$.data.name") { value("유류 재고 관리") }
                    jsonPath("$.data.domain") { value("oil-admin") }
                    jsonPath("$.data.type") { value("FE_BE") }
                    jsonPath("$.data.category") { value("ETC") }
                    jsonPath("$.data.template.name") { value("fullstack") }
                    jsonPath("$.data.status") { value("DEVELOPING") }
                    jsonPath("$.data.owner.memberId") { value(ownerId) }
                    jsonPath("$.data.repoUrl") { value(REPO) }
                    jsonPath("$.data.serviceUrl") { value("https://oil-admin.gscode.co.kr") }
                }
        val newId =
            result
                .andReturn()
                .response
                .getHeader("Location")!!
                .substringAfterLast('/')
                .toLong()

        assertEquals("DISPOSED", appColumn(sourceId, "status"))
        assertEquals(REPO, appColumn(newId, "repo_url"))
        // 저장소 주소는 그대로이고 이름만 새 도메인으로 바꿉니다. 새 저장소를 만들거나 지우지 않습니다.
        assertEquals(listOf(REPO to "oil-admin"), gitLab.renames)
        assertEquals(emptyList(), gitLab.forkRequests)
        assertEquals(emptyList(), gitLab.deleted)
        // 이전 프로젝트의 pod와 정적 앱 파일은 지웁니다.
        assertTrue(manifests.files.keys.none { it.startsWith("apps/oil-stock-$sourceId/") })
        assertEquals(listOf("oil-stock-$sourceId"), staticFiles.deleted)
        // 이전 프로젝트의 이미지 저장소도 지웁니다. 새 프로젝트는 확인용 배포 때 새 ID의 저장소에 빌드합니다.
        assertEquals(listOf("apps/oil-stock-$sourceId"), ecr.deleted.map { it.repositoryName() })
        assertEquals(listOf("platform/deployment-backend"), ecr.repositories)
        // 이전 앱의 나머지 전용 자원(앱 DB·백업·Jenkins Job 등)도 프로젝트 삭제와 같이 지우고 최종 정리 기록을 남깁니다(S15P31A406-526).
        assertEquals(
            1,
            jdbcTemplate.queryForObject(
                "SELECT count(*) FROM lifecycle_event WHERE app_id = ? AND event_type = 'PURGED'",
                Int::class.java,
                sourceId,
            ),
        )
    }

    @Test
    fun `이전 프로젝트의 이름과 도메인을 그대로 쓰면서 배포 방식만 바꿀 수 있다`() {
        transfer(ownerId, body(type = "FE_BE", templateId = fullstackId)).andExpect {
            status { isCreated() }
            jsonPath("$.data.domain") { value("oil-stock") }
        }

        assertEquals(emptyList(), gitLab.renames)
        assertEquals(1, count("SELECT count(*) FROM app WHERE domain = 'oil-stock' AND status <> 'DISPOSED'"))
    }

    @Test
    fun `type을 생략하면 새 템플릿이 정한 앱 타입으로 옮긴다`() {
        transfer(ownerId, body(type = null, templateId = fullstackId)).andExpect {
            status { isCreated() }
            jsonPath("$.data.type") { value("FE_BE") }
        }
    }

    @Test
    fun `지원하지 않거나 템플릿과 어긋난 앱 타입이면 400으로 거절하고 이전 프로젝트를 그대로 둔다`() {
        listOf(
            "FE_ONLY" to frontendId,
            "FE_BE_DB" to fullstackId,
            "FE_BE" to frontendId,
            "STATIC_WEBSITE" to fullstackId,
        ).forEach { (type, template) ->
            transfer(ownerId, body(domain = "oil-new", type = type, templateId = template)).andExpect {
                error(400, "ERR-COMMON-01")
                jsonPath("$.error.fields.length()") { value(1) }
                jsonPath("$.error.fields[0].field") { value("type") }
            }
        }

        assertEquals("OPERATING", appColumn(sourceId, "status"))
        assertEquals(1, count("SELECT count(*) FROM app"))
        assertEquals(emptyList(), gitLab.renames)
        assertEquals(emptyList(), staticFiles.deleted)
    }

    @Test
    fun `관리자도 이관할 수 있고 담당 현업자는 그대로다`() {
        transfer(otherId, body()).andExpect { error(403, "ERR-COMMON-03") }

        transfer(adminId, body(domain = "oil-new")).andExpect {
            status { isCreated() }
            jsonPath("$.data.owner.memberId") { value(ownerId) }
        }
    }

    @Test
    fun `새 이름이나 도메인이 다른 앱과 겹치면 거절하고 아무것도 바꾸지 않는다`() {
        jdbcTemplate.update(
            "INSERT INTO app (name, type, category, owner_id, template_id, domain) VALUES ('판매 실적', 'FE_BE', 'ETC', ?, ?, 'sales')",
            otherId,
            frontendId,
        )

        transfer(ownerId, body(domain = "sales")).andExpect { error(409, "ERR-PROJ-04") }
        transfer(ownerId, body(name = "판매 실적", domain = "oil-new")).andExpect { error(409, "ERR-PROJ-02") }

        assertEquals("OPERATING", appColumn(sourceId, "status"))
        assertEquals(0, manifests.commits.size)
        assertEquals(emptyList(), gitLab.renames)
    }

    @Test
    fun `승인 대기 중인 공개 요청이 있거나 저장소가 없으면 이관할 수 없다`() {
        jdbcTemplate.update(
            "INSERT INTO publish_request (app_id, requester_id, image_name, change_log) VALUES (?, ?, 'registry/apps/x@sha256:1', '변경')",
            sourceId,
            ownerId,
        )
        transfer(ownerId, body()).andExpect { error(409, "ERR-PROJ-07") }

        jdbcTemplate.update("DELETE FROM publish_request")
        jdbcTemplate.update("UPDATE app SET repo_url = NULL WHERE app_id = ?", sourceId)
        transfer(ownerId, body()).andExpect { error(400, "ERR-REPO-03") }
        assertEquals("OPERATING", appColumn(sourceId, "status"))
    }

    @Test
    fun `실행 자원을 지우다 실패하면 502로 응답하고 이전 프로젝트를 그대로 둔다`() {
        staticFiles.failOnDelete = true

        transfer(ownerId, body(domain = "oil-new")).andExpect { error(502, "ERR-COMMON-07") }

        assertEquals("OPERATING", appColumn(sourceId, "status"))
        assertEquals(0, count("SELECT count(*) FROM app WHERE domain = 'oil-new'"))
    }

    @Test
    fun `등록 중 저장소를 만들지 못하면 만든 저장소를 지우고 등록을 되돌린다`() {
        gitLab.failOnInvite = true

        mockMvc
            .post("/api/v1/projects") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId))
                contentType = MediaType.APPLICATION_JSON
                content =
                    """{"name": "새 앱", "domain": "new-app", "type": "STATIC_WEBSITE", "category": "DASHBOARD", "templateId": $frontendId}"""
            }.andExpect { error(502, "ERR-COMMON-07") }

        assertEquals(0, count("SELECT count(*) FROM app WHERE domain = 'new-app'"))
        assertEquals(listOf("gscode-apps/" + gitLab.forkRequests.single().path), gitLab.deleted)
    }

    private fun transfer(
        asMember: Long,
        content: String,
    ): ResultActionsDsl =
        mockMvc.post("/api/v1/projects/$sourceId/transfer") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(asMember))
            contentType = MediaType.APPLICATION_JSON
            this.content = content
        }

    private fun body(
        name: String = "유류 재고",
        domain: String = "oil-stock",
        type: String? = "STATIC_WEBSITE",
        category: String = "DASHBOARD",
        templateId: Long = frontendId,
    ): String {
        val typeField = type?.let { "\"type\": \"$it\", " } ?: ""
        return """
            {"name": "$name", "domain": "$domain", $typeField"category": "$category", "description": "재고 현황", "templateId": $templateId}
            """.trimIndent()
    }

    private fun appColumn(
        appId: Long,
        column: String,
    ): String? = jdbcTemplate.queryForObject("SELECT $column::text FROM app WHERE app_id = ?", String::class.java, appId)

    private fun count(sql: String): Int = checkNotNull(jdbcTemplate.queryForObject(sql, Int::class.java))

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
        const val REPO = "gscode-apps/oil-stock-20261001090000"
        const val REGISTRY = "123456789012.dkr.ecr.us-east-2.amazonaws.com"
    }
}
