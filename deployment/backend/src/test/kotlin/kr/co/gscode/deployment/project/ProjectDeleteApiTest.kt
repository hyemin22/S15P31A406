package kr.co.gscode.deployment.project

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.common.rules.RuleStorageProperties
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.appdb.AppDbProperties
import kr.co.gscode.deployment.appdb.AppPurgeResources
import kr.co.gscode.deployment.argocd.FakeArgoCdClient
import kr.co.gscode.deployment.deploy.domain.DeploymentId
import kr.co.gscode.deployment.gitlab.FakeGitLabClient
import kr.co.gscode.deployment.manifest.FakeDeployManifestStore
import kr.co.gscode.deployment.staticfile.FakeStaticFileStore
import kr.co.gscode.deployment.staticfile.StaticFileProperties
import kr.co.gscode.deployment.webhook.WebhookTokenInterceptor
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MockMvcResultMatchersDsl
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import software.amazon.awssdk.services.ecr.EcrClient
import software.amazon.awssdk.services.ecr.model.DeleteRepositoryRequest
import software.amazon.awssdk.services.ecr.model.DeleteRepositoryResponse
import software.amazon.awssdk.services.ecr.model.DescribeRepositoriesRequest
import software.amazon.awssdk.services.ecr.model.DescribeRepositoriesResponse
import software.amazon.awssdk.services.ecr.model.EcrException
import software.amazon.awssdk.services.ecr.model.Repository
import software.amazon.awssdk.services.ecr.model.RepositoryNotFoundException
import tools.jackson.databind.json.JsonMapper
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * PROJ-09 프로젝트 삭제 통합 테스트입니다. 배포 정의 저장소, 정적 앱 파일, 이미지 저장소(ECR)는 가짜로 확인합니다.
 * 지우다 실패하면 앱 상태가 그대로인지 보려고 테스트 트랜잭션을 쓰지 않고, 끝나면 데이터를 지웁니다.
 */
@IntegrationTest
@Import(ProjectDeleteApiTest.FakeEcrConfiguration::class)
@TestPropertySource(properties = ["gscode.app-cleanup.registry=123456789012.dkr.ecr.us-east-2.amazonaws.com"])
class ProjectDeleteApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val manifests: FakeDeployManifestStore,
    @Autowired private val argoCd: FakeArgoCdClient,
    @Autowired private val staticFiles: FakeStaticFileStore,
    @Autowired private val gitLab: FakeGitLabClient,
    @Autowired private val ecr: FakeEcr,
) {
    private var ownerId = 0L
    private var otherId = 0L
    private var adminId = 0L
    private var templateId = 0L
    private var projectId = 0L
    private val appDir: String
        get() = "oil-stock-$projectId"

    @BeforeEach
    fun setUp() {
        manifests.reset()
        argoCd.reset()
        staticFiles.reset()
        gitLab.reset()
        ecr.reset()
        gitLab.addProject("templates/frontend")
        gitLab.addProject(REPO)
        manifests.enabled = true
        ownerId = insertMember("owner", "DEVELOPER")
        otherId = insertMember("other", "DEVELOPER")
        adminId = insertMember("admin", "ADMIN")
        templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('frontend', 'templates/frontend') RETURNING template_id")
        projectId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain, status, develop_image_name, repo_url)
                VALUES ('유류 재고', 'STATIC_WEBSITE', 'DASHBOARD', $ownerId, $templateId, 'oil-stock', 'OPERATING', 'registry/apps/x@sha256:1', '$REPO')
                RETURNING app_id
                """.trimIndent(),
            )
        listOf("app.yaml", "routing.yaml", "releases/$projectId-a/values.yaml").forEach { manifests.files["apps/$appDir/$it"] = "x" }
        manifests.files["apps/other-app-999/app.yaml"] = "x"
        staticFiles.keys += "$appDir/sha256-a/index.html"
        staticFiles.keys += "oil-stock-${projectId}0/sha256-b/index.html"
    }

    @AfterEach
    fun cleanUp() {
        manifests.reset()
        argoCd.reset()
        staticFiles.reset()
        gitLab.reset()
        listOf("publish_request", "app", "template", "member").forEach { jdbcTemplate.update("DELETE FROM $it") }
    }

    @Test
    fun `담당 현업자가 삭제하면 배포 정의, 정적 앱 파일, 저장소를 지우고 앱을 폐기한다`() {
        delete(ownerId).andExpect {
            status { isNoContent() }
            content { string("") }
        }

        assertEquals("DISPOSED", appStatus())
        assertTrue(manifests.files.keys.none { it.startsWith("apps/$appDir/") })
        assertTrue(manifests.files.containsKey("apps/other-app-999/app.yaml"))
        assertEquals("deploy: $appDir 앱 삭제", manifests.commits.single().message)
        assertEquals(listOf(appDir), staticFiles.deleted)
        assertEquals(setOf("oil-stock-${projectId}0/sha256-b/index.html"), staticFiles.keys.toSet())
        assertEquals(listOf(REPO), gitLab.deleted)
        assertTrue(!gitLab.exists(REPO))

        // 폐기한 앱은 다시 지울 수도, 조회할 수도 없고 목록에서도 빠집니다.
        delete(ownerId).andExpect { error(404, "ERR-PROJ-01") }
        mockMvc
            .get("/api/v1/projects/$projectId") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId)) }
            .andExpect { error(404, "ERR-PROJ-01") }
        mockMvc
            .get("/api/v1/dashboard/me") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId)) }
            .andExpect { jsonPath("$.data.summary.total") { value(0) } }
    }

    @Test
    fun `삭제한 뒤 도착한 웹훅은 배포 정의를 다시 만들지 않는다`() {
        delete(ownerId).andExpect { status { isNoContent() } }
        val commits = manifests.commits.size

        mockMvc
            .post("/api/v1/webhooks/jenkins") {
                header(WebhookTokenInterceptor.TOKEN_HEADER, "test-webhook-token")
                contentType = MediaType.APPLICATION_JSON
                content =
                    """
                    {"requestId": "${DeploymentId.create(projectId).value}", "projectId": $projectId, "result": "SUCCESS",
                     "buildNumber": 2, "imageName": "registry/apps/$appDir@sha256:${"c".repeat(64)}"}
                    """.trimIndent()
            }.andExpect { status { isNoContent() } }

        assertEquals(commits, manifests.commits.size)
        assertTrue(manifests.files.keys.none { it.startsWith("apps/$appDir/") })
    }

    @Test
    fun `다른 회원은 지울 수 없고 관리자는 지울 수 있다`() {
        delete(otherId).andExpect { error(403, "ERR-COMMON-03") }
        assertEquals("OPERATING", appStatus())

        delete(adminId).andExpect { status { isNoContent() } }
        assertEquals("DISPOSED", appStatus())
    }

    @Test
    fun `승인 대기 중인 공개 요청이 있으면 ERR-PROJ-07로 거절하고 아무것도 지우지 않는다`() {
        jdbcTemplate.update(
            "INSERT INTO publish_request (app_id, requester_id, image_name, change_log) VALUES (?, ?, 'registry/apps/x@sha256:1', '변경')",
            projectId,
            ownerId,
        )

        delete(ownerId).andExpect { error(409, "ERR-PROJ-07") }

        assertEquals("OPERATING", appStatus())
        assertEquals(0, manifests.commits.size)
        assertEquals(emptyList(), staticFiles.deleted)
    }

    @Test
    fun `자원을 지우다 실패하면 502로 응답하고 앱은 그대로 두며 다시 요청하면 남은 것을 지운다`() {
        staticFiles.failOnDelete = true

        delete(ownerId).andExpect { error(502, "ERR-COMMON-07") }
        assertEquals("OPERATING", appStatus())

        staticFiles.failOnDelete = false
        delete(ownerId).andExpect { status { isNoContent() } }
        assertEquals("DISPOSED", appStatus())
        assertEquals(1, manifests.commits.size)
        assertTrue(staticFiles.keys.none { it.startsWith("$appDir/") })
    }

    @Test
    fun `저장소를 지우지 못하면 502로 응답하고 앱은 그대로 둔다`() {
        gitLab.failOnDelete = true

        delete(ownerId).andExpect { error(502, "ERR-COMMON-07") }
        assertEquals("OPERATING", appStatus())

        gitLab.failOnDelete = false
        delete(ownerId).andExpect { status { isNoContent() } }
        assertEquals(listOf(REPO), gitLab.deleted)
    }

    @Test
    fun `삭제한 앱의 이름과 도메인으로 새 앱을 만들 수 있다`() {
        delete(ownerId).andExpect { status { isNoContent() } }

        mockMvc
            .post("/api/v1/projects") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId))
                contentType = MediaType.APPLICATION_JSON
                content =
                    """{"name": "유류 재고", "domain": "oil-stock", "type": "STATIC_WEBSITE", "category": "DASHBOARD", "templateId": $templateId}"""
            }.andExpect { status { isCreated() } }
    }

    @Test
    fun `앱의 이미지 저장소를 지우고 다른 앱이 쓰는 저장소와 다른 앱 ID의 저장소는 남긴다`() {
        val own = "apps/$appDir"
        val old = "apps/oil-stock-old-$projectId"
        val found = "apps/found-$projectId"
        val shared = "apps/shared-$projectId"
        jdbcTemplate.update("UPDATE app SET develop_image_name = ? WHERE app_id = ?", "$REGISTRY/$own@$DIGEST", projectId)
        // 공개 요청 기록에만 남은 산출물과, 기록은 없지만 레지스트리에서 찾은 같은 앱 ID의 저장소도 지웁니다.
        jdbcTemplate.update(
            "INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status) VALUES (?, ?, ?, '변경', 'REJECTED')",
            projectId,
            ownerId,
            "$REGISTRY/$old@$DIGEST",
        )
        jdbcTemplate.update(
            """
            INSERT INTO app (name, type, category, owner_id, template_id, domain, status, develop_image_name)
            VALUES ('공유 앱', 'STATIC_WEBSITE', 'DASHBOARD', ?, ?, 'shared-app', 'OPERATING', ?)
            """.trimIndent(),
            ownerId,
            templateId,
            "$REGISTRY/$shared@$DIGEST",
        )
        ecr.repositories += listOf(own, old, found, shared, "apps/oil-stock-${projectId}0", "platform/deployment-backend")

        delete(ownerId).andExpect { status { isNoContent() } }

        assertEquals("DISPOSED", appStatus())
        assertEquals(setOf(own, old, found), ecr.deleted.map { it.repositoryName() }.toSet())
        assertTrue(ecr.deleted.all { it.registryId() == ACCOUNT && it.force() })
        assertEquals(setOf(shared, "apps/oil-stock-${projectId}0", "platform/deployment-backend"), ecr.repositories.toSet())
    }

    @Test
    fun `이미지 저장소를 지우지 못하면 502로 응답하고 앱과 GitLab 저장소를 그대로 두며 다시 요청하면 남은 것을 지운다`() {
        jdbcTemplate.update("UPDATE app SET develop_image_name = ? WHERE app_id = ?", "$REGISTRY/apps/$appDir@$DIGEST", projectId)
        ecr.repositories += listOf("apps/$appDir", "apps/found-$projectId")
        ecr.failOn = "apps/found-$projectId"

        delete(ownerId).andExpect { error(502, "ERR-COMMON-07") }
        assertEquals("OPERATING", appStatus())
        assertEquals(emptyList(), gitLab.deleted)

        ecr.failOn = null
        delete(ownerId).andExpect { status { isNoContent() } }
        assertEquals("DISPOSED", appStatus())
        assertTrue(ecr.repositories.isEmpty())
        assertEquals(listOf(REPO), gitLab.deleted)
    }

    private fun delete(asMember: Long): ResultActionsDsl =
        mockMvc.delete("/api/v1/projects/$projectId") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(asMember)) }

    private fun appStatus(): String? = jdbcTemplate.queryForObject("SELECT status FROM app WHERE app_id = ?", String::class.java, projectId)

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

    /** 정해 둔 저장소 목록을 돌려주고 삭제 요청을 모은다. [failOn] 저장소는 ECR 오류로 지우지 못한다. */
    class FakeEcr : EcrClient {
        val repositories = mutableListOf<String>()
        val deleted = mutableListOf<DeleteRepositoryRequest>()
        var failOn: String? = null

        fun reset() {
            repositories.clear()
            deleted.clear()
            failOn = null
        }

        override fun describeRepositories(request: DescribeRepositoriesRequest): DescribeRepositoriesResponse =
            DescribeRepositoriesResponse
                .builder()
                .repositories(
                    repositories.map {
                        Repository
                            .builder()
                            .registryId(request.registryId())
                            .repositoryName(it)
                            .build()
                    },
                ).build()

        override fun deleteRepository(request: DeleteRepositoryRequest): DeleteRepositoryResponse {
            if (request.repositoryName() == failOn) throw EcrException.builder().message("throttled").build()
            if (!repositories.remove(request.repositoryName())) throw RepositoryNotFoundException.builder().build()
            deleted += request
            return DeleteRepositoryResponse.builder().build()
        }

        override fun serviceName(): String = "ecr"

        override fun close() = Unit
    }

    /**
     * 운영처럼 레지스트리를 ECR로 두고(@TestPropertySource), ECR 호출만 가짜로 바꾼다.
     * 레지스트리의 `@Value`는 필드에도 붙어 생성 뒤 설정값으로 다시 주입되므로, 생성자 인자가 아니라 설정값으로 넣는다.
     */
    @TestConfiguration(proxyBeanMethods = false)
    class FakeEcrConfiguration {
        @Bean
        fun fakeEcr() = FakeEcr()

        @Bean
        @Primary
        fun fakeEcrPurgeResources(
            properties: AppDbProperties,
            jdbc: JdbcTemplate,
            json: JsonMapper,
            staticFiles: StaticFileProperties,
            guides: RuleStorageProperties,
            fakeEcr: FakeEcr,
        ): AppPurgeResources =
            object : AppPurgeResources(properties, jdbc, json, staticFiles, guides, REGISTRY) {
                override val ecr: EcrClient = fakeEcr
            }
    }

    private companion object {
        const val REPO = "gscode-apps/oil-stock-20261001090000"
        const val ACCOUNT = "123456789012"
        const val REGISTRY = "$ACCOUNT.dkr.ecr.us-east-2.amazonaws.com"
        val DIGEST = "sha256:${"a".repeat(64)}"
    }
}
