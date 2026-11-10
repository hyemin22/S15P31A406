package kr.co.gscode.deployment.project

import jakarta.persistence.EntityManager
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.gitlab.FakeGitLabClient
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
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** PROJ-02·03·04·05 통합 테스트입니다. 테스트마다 트랜잭션을 되돌려 DB를 비웁니다. */
@IntegrationTest
@Transactional
class ProjectApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val gitLab: FakeGitLabClient,
    @Autowired private val entityManager: EntityManager,
) {
    private var memberId = 0L
    private var templateId = 0L
    private var fullstackId = 0L
    private var dataSourceId = 0L

    @BeforeEach
    fun setUp() {
        memberId = insertMember("developer", "ACTIVE")
        templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('frontend', 'test/frontend') RETURNING template_id")
        gitLab.reset()
        gitLab.addProject("test/frontend")
        fullstackId = queryForId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'test/fullstack') RETURNING template_id")
        gitLab.addProject("test/fullstack")
        dataSourceId =
            queryForId(
                """
                INSERT INTO data_source (target, key, permission, display_name)
                VALUES ('ATHENA_TABLE', 'sample.sales', '{READ}', '판매 실적') RETURNING data_source_id
                """.trimIndent(),
            )
    }

    @Test
    fun `프로젝트를 등록하면 201과 Location, 상세 정보를 응답한다`() {
        val result =
            createProject(body(dataSourceIds = "[$dataSourceId, $dataSourceId]")).andExpect {
                status { isCreated() }
                header { exists("Location") }
                jsonPath("$.data.name") { value("유류 재고 대시보드") }
                jsonPath("$.data.domain") { value("oil-stock") }
                jsonPath("$.data.type") { value("STATIC_WEBSITE") }
                jsonPath("$.data.category") { value("DASHBOARD") }
                jsonPath("$.data.status") { value("DEVELOPING") }
                jsonPath("$.data.owner.memberId") { value(memberId) }
                jsonPath("$.data.template.templateId") { value(templateId) }
                jsonPath("$.data.dataSources.length()") { value(1) }
                jsonPath("$.data.dataSources[0].displayName") { value("판매 실적") }
                jsonPath("$.data.dataSources[0].grantedAt") { value(null) }
                jsonPath("$.data.repoUrl") { value(matchesPattern("""gscode-apps/oil-stock-\d{14}""")) }
                jsonPath("$.data.repoWebUrl") { value(matchesPattern("""https://gitlab\.example\.com/gscode-apps/oil-stock-\d{14}""")) }
                jsonPath("$.data.repoCloneUrl") { value(matchesPattern(""".+\.git""")) }
                jsonPath("$.data.serviceUrl") { value("https://oil-stock.gscode.co.kr") }
                jsonPath("$.data.devServiceUrl") { value("https://oil-stock.dev.gscode.co.kr") }
                jsonPath("$.data.createdAt") { isString() }
            }
        val location = result.andReturn().response.getHeader("Location")
        val projectId = jdbcTemplate.queryForObject("SELECT app_id FROM app WHERE domain = 'oil-stock'", Long::class.java)
        assertEquals("/api/v1/projects/$projectId", location)
        assertNull(jdbcTemplate.queryForObject("SELECT granted_at FROM app_data_source", Any::class.java))
    }

    @Test
    fun `등록하면 저장소를 만들고 담당 현업자를 Developer로 초대하며 기본 브랜치를 연다`() {
        createProject(body()).andExpect { status { isCreated() } }

        entityManager.flush()
        val path = checkNotNull(jdbcTemplate.queryForObject("SELECT repo_url FROM app WHERE domain = 'oil-stock'", String::class.java))
        val request = gitLab.forkRequests.single()
        assertEquals(path, "gscode-apps/" + request.path)
        assertEquals(request.path, request.name)
        assertEquals("유류 재고 대시보드", request.description)
        assertEquals(listOf(FakeGitLabClient.Invitation(path, "developer@example.com", GitLabAccessLevel.DEVELOPER)), gitLab.invitations)
        assertEquals(listOf(FakeGitLabClient.Protection(path, "main", GitLabAccessLevel.DEVELOPER)), gitLab.protections)
    }

    @Test
    fun `같은 GitLab 그룹에 도메인과 같은 이름의 저장소가 있어도 등록한다`() {
        // 같은 그룹을 쓰는 다른 환경(로컬 E2E 등)이 이름을 도메인으로 만든 저장소입니다(S15P31A406-310).
        gitLab.addProject("gscode-apps/oil-stock-20261001090000", name = "oil-stock")

        createProject(body()).andExpect { status { isCreated() } }

        assertTrue(
            gitLab.forkRequests
                .single()
                .name
                .startsWith("oil-stock-"),
        )
    }

    @Test
    fun `등록한 프로젝트를 상세 조회할 수 있다`() {
        createProject(body())
        val projectId = jdbcTemplate.queryForObject("SELECT app_id FROM app WHERE domain = 'oil-stock'", Long::class.java)

        mockMvc
            .get("/api/v1/projects/$projectId") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.projectId") { value(projectId) }
                jsonPath("$.data.owner.name") { value("developer") }
                jsonPath("$.data.pendingPublishRequest") { value(null) }
                jsonPath("$.data.latestReview") { value(null) }
            }
    }

    @Test
    fun `승인 대기 중인 공개 요청이 있으면 상세에 요청 번호와 요청자를 담는다`() {
        val projectId = createdProjectId()
        jdbcTemplate.update(
            "INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status) VALUES (?, ?, 'gscode/oil-stock:1', '첫 공개', 'CANCELED')",
            projectId,
            memberId,
        )
        val pendingId =
            queryForId(
                """
                INSERT INTO publish_request (app_id, requester_id, image_name, change_log)
                VALUES ($projectId, $memberId, 'gscode/oil-stock:2', '다시 공개') RETURNING publish_request_id
                """.trimIndent(),
            )

        mockMvc
            .get("/api/v1/projects/$projectId") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.pendingPublishRequest.publishRequestId") { value(pendingId) }
                jsonPath("$.data.pendingPublishRequest.requesterId") { value(memberId) }
                jsonPath("$.data.pendingPublishRequest.requestedAt") { exists() }
            }
    }

    @Test
    fun `상세에 취소를 뺀 마지막 심사 결과와 의견을 담는다`() {
        val projectId = createdProjectId()
        jdbcTemplate.update(
            """
            INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status, reviewer_id, reviewer_comment, closed_at)
            VALUES (?, ?, 'gscode/oil-stock:1', '첫 공개', 'APPROVED', ?, NULL, now())
            """.trimIndent(),
            projectId,
            memberId,
            memberId,
        )
        val rejectedId =
            queryForId(
                """
                INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status, reviewer_id, reviewer_comment, closed_at)
                VALUES ($projectId, $memberId, 'gscode/oil-stock:2', '업데이트', 'REJECTED', $memberId, '개인정보가 보입니다', now())
                RETURNING publish_request_id
                """.trimIndent(),
            )
        jdbcTemplate.update(
            "INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status, closed_at) VALUES (?, ?, 'gscode/oil-stock:3', '다시', 'CANCELED', now())",
            projectId,
            memberId,
        )

        mockMvc
            .get("/api/v1/projects/$projectId") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.latestReview.publishRequestId") { value(rejectedId) }
                jsonPath("$.data.latestReview.status") { value("REJECTED") }
                jsonPath("$.data.latestReview.reviewerComment") { value("개인정보가 보입니다") }
                jsonPath("$.data.latestReview.requestedAt") { exists() }
                jsonPath("$.data.latestReview.closedAt") { exists() }
            }
    }

    @Test
    fun `없는 프로젝트는 ERR-PROJ-01로 응답한다`() {
        mockMvc
            .get("/api/v1/projects/999999") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId)) }
            .andExpect { error(404, "ERR-PROJ-01") }
    }

    @Test
    fun `이름이 겹치면 번호를 붙이고 도메인 중복은 409로 응답한다`() {
        createProject(body()).andExpect { status { isCreated() } }

        createProject(body(domain = "other-domain")).andExpect {
            status { isCreated() }
            jsonPath("$.data.name") { value("유류 재고 대시보드-2") }
            jsonPath("$.data.domain") { value("other-domain") }
        }
        createProject(body(domain = "third-domain")).andExpect {
            status { isCreated() }
            jsonPath("$.data.name") { value("유류 재고 대시보드-3") }
        }
        assertEquals("유류 재고 대시보드-3", gitLab.forkRequests.last().description)
        createProject(body(name = "다른 이름")).andExpect { error(409, "ERR-PROJ-04") }
    }

    @Test
    fun `100자 이름의 중복도 접미사를 포함해 100자 안에서 생성한다`() {
        val name = "가".repeat(100)
        createProject(body(name = name)).andExpect { status { isCreated() } }
        createProject(body(name = name, domain = "numbered-name")).andExpect {
            status { isCreated() }
            jsonPath("$.data.name") { value(name.take(98) + "-2") }
        }
    }

    @Test
    fun `폐기된 앱의 이름과 도메인은 다시 쓸 수 있다`() {
        createProject(body()).andExpect { status { isCreated() } }
        // 삭제(PROJ-09)처럼 저장소도 지웁니다. 같은 초에 다시 만들면 저장소 경로(<도메인>-<생성일시>)가 겹치기 때문입니다.
        entityManager.flush()
        gitLab.deleteProject(checkNotNull(jdbcTemplate.queryForObject("SELECT repo_url FROM app", String::class.java)))
        jdbcTemplate.update("UPDATE app SET status = 'DISPOSED'")

        createProject(body()).andExpect { status { isCreated() } }
    }

    @Test
    fun `복구 가능한 앱의 이름은 예약하고 새 이름에 번호를 붙인다`() {
        createProject(body()).andExpect { status { isCreated() } }
        entityManager.flush()
        gitLab.deleteProject(checkNotNull(jdbcTemplate.queryForObject("SELECT repo_url FROM app", String::class.java)))
        jdbcTemplate.update("UPDATE app SET status = 'DISPOSED'")
        jdbcTemplate.update("INSERT INTO lifecycle_event (app_id, event_type) SELECT app_id, 'DISPOSED' FROM app")

        createProject(body(domain = "other-domain")).andExpect {
            status { isCreated() }
            jsonPath("$.data.name") { value("유류 재고 대시보드-2") }
        }
        createProject(body(name = "다른 이름")).andExpect { error(409, "ERR-PROJ-04") }
        checkDomain("oil-stock").andExpect { jsonPath("$.data.reason") { value("DUPLICATED") } }

        // 백업 삭제일에 실행 자원까지 지우면(최종 정리) 다시 쓸 수 있습니다.
        jdbcTemplate.update("INSERT INTO lifecycle_event (app_id, event_type) SELECT app_id, 'PURGED' FROM app WHERE status = 'DISPOSED'")
        createProject(body()).andExpect { status { isCreated() } }
    }

    @Test
    fun `운영 관리 정리 작업이 진행 중이면 삭제·이관을 거절하고, 끝나면 삭제할 수 있다`() {
        createProject(body()).andExpect { status { isCreated() } }
        entityManager.flush()
        val projectId = checkNotNull(jdbcTemplate.queryForObject("SELECT app_id FROM app", Long::class.java))
        jdbcTemplate.update("UPDATE app SET status = 'STOPPED'")
        jdbcTemplate.update("INSERT INTO lifecycle_event (app_id, event_type) VALUES (?, 'DISPOSE_STARTED')", projectId)

        mockMvc
            .delete("/api/v1/projects/$projectId") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId)) }
            .andExpect { error(409, "ERR-SVC-01") }
        mockMvc
            .post("/api/v1/projects/$projectId/transfer") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId))
                contentType = MediaType.APPLICATION_JSON
                content = body(domain = "oil-new", type = null, templateId = fullstackId)
            }.andExpect { error(409, "ERR-SVC-01") }
        assertEquals("STOPPED", jdbcTemplate.queryForObject("SELECT status::text FROM app", String::class.java))

        jdbcTemplate.update("INSERT INTO lifecycle_event (app_id, event_type) VALUES (?, 'DISPOSE_FAILED')", projectId)
        mockMvc
            .delete("/api/v1/projects/$projectId") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId)) }
            .andExpect { status { isNoContent() } }
    }

    @Test
    fun `복구한 뒤 삭제한 앱의 이름과 도메인은 다시 쓸 수 있다`() {
        createProject(body()).andExpect { status { isCreated() } }
        entityManager.flush()
        gitLab.deleteProject(checkNotNull(jdbcTemplate.queryForObject("SELECT repo_url FROM app", String::class.java)))
        jdbcTemplate.update("INSERT INTO lifecycle_event (app_id, event_type) SELECT app_id, 'DISPOSED' FROM app")
        jdbcTemplate.update("INSERT INTO lifecycle_event (app_id, event_type) SELECT app_id, 'RESTORED' FROM app")
        jdbcTemplate.update("UPDATE app SET status = 'DISPOSED'")

        createProject(body()).andExpect { status { isCreated() } }
    }

    @Test
    fun `관리자가 정한 회원별 상한까지 등록할 수 있다`() {
        jdbcTemplate.update("UPDATE member SET project_limit = 1 WHERE member_id = ?", memberId)
        createProject(body(name = "앱 0", domain = "app-0")).andExpect { status { isCreated() } }
        createProject(body(name = "앱 1", domain = "app-1")).andExpect { error(409, "ERR-PROJ-06") }

        // 테스트는 한 트랜잭션이라, SQL로 바꾼 상한을 읽도록 이미 읽은 회원을 비웁니다(요청마다 새로 읽는 운영과 같게).
        entityManager.flush()
        jdbcTemplate.update("UPDATE member SET project_limit = 2 WHERE member_id = ?", memberId)
        entityManager.clear()
        createProject(body(name = "앱 1", domain = "app-1")).andExpect { status { isCreated() } }

        // 상한을 이미 담당한 개수보다 낮춰도 기존 프로젝트는 그대로 두고 새 등록만 막습니다.
        entityManager.flush()
        jdbcTemplate.update("UPDATE member SET project_limit = 0 WHERE member_id = ?", memberId)
        entityManager.clear()
        createProject(body(name = "앱 2", domain = "app-2")).andExpect { error(409, "ERR-PROJ-06") }
        assertEquals(2, jdbcTemplate.queryForObject("SELECT count(*) FROM app WHERE status <> 'DISPOSED'", Int::class.java))
    }

    @Test
    fun `상한을 바꾸지 않은 회원은 폐기되지 않은 프로젝트를 5개까지 등록할 수 있다`() {
        repeat(5) { createProject(body(name = "앱 $it", domain = "app-$it")).andExpect { status { isCreated() } } }

        createProject(body(name = "앱 6", domain = "app-6")).andExpect { error(409, "ERR-PROJ-06") }

        jdbcTemplate.update("UPDATE app SET status = 'DISPOSED' WHERE domain = 'app-0'")
        createProject(body(name = "앱 6", domain = "app-6")).andExpect { status { isCreated() } }
    }

    @Test
    fun `없거나 지원이 끝난 템플릿은 ERR-PROJ-03으로 응답한다`() {
        createProject(body(templateId = 999999)).andExpect { error(404, "ERR-PROJ-03") }

        jdbcTemplate.update("UPDATE template SET status = 'DEPRECATED'")
        createProject(body()).andExpect { error(404, "ERR-PROJ-03") }
    }

    @Test
    fun `없는 데이터 소스는 ERR-PROJ-05로 응답한다`() {
        createProject(body(dataSourceIds = "[$dataSourceId, 999999]")).andExpect { error(404, "ERR-PROJ-05") }
    }

    @Test
    fun `요청 값이 틀리면 400과 문제가 된 필드를 담는다`() {
        createProject("""{"domain": "Oil_Stock", "type": "STATIC_WEBSITE", "category": "DASHBOARD", "templateId": $templateId}""")
            .andExpect {
                error(400, "ERR-COMMON-01")
                jsonPath("$.error.fields[?(@.field == 'name')].reason") { value("필수 값입니다.") }
                jsonPath("$.error.fields[?(@.field == 'domain')]") { exists() }
            }
        createProject(body(domain = "dev")).andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[0].field") { value("domain") }
        }
        createProject(body(type = "UNKNOWN")).andExpect { error(400, "ERR-COMMON-01") }
    }

    @Test
    fun `앱 타입은 템플릿이 정하고 생략하면 템플릿 값으로 등록한다`() {
        createProject(body(name = "정적 앱", domain = "static-app", type = "STATIC_WEBSITE")).andExpect {
            status { isCreated() }
            jsonPath("$.data.type") { value("STATIC_WEBSITE") }
        }
        createProject(body(name = "웹앱", domain = "web-app", type = "FE_BE", templateId = fullstackId)).andExpect {
            status { isCreated() }
            jsonPath("$.data.type") { value("FE_BE") }
        }
        createProject(body(name = "정적 앱 2", domain = "static-app-2", type = null)).andExpect {
            status { isCreated() }
            jsonPath("$.data.type") { value("STATIC_WEBSITE") }
        }
        createProject(body(name = "웹앱 2", domain = "web-app-2", type = null, templateId = fullstackId)).andExpect {
            status { isCreated() }
            jsonPath("$.data.type") { value("FE_BE") }
        }
    }

    @Test
    fun `지원하지 않거나 템플릿과 어긋난 앱 타입은 400으로 거절하고 저장소를 만들지 않는다`() {
        listOf(
            "FE_ONLY" to templateId,
            "FE_BE_DB" to fullstackId,
            "FE_BE" to templateId,
            "STATIC_WEBSITE" to fullstackId,
        ).forEach { (type, template) ->
            createProject(body(type = type, templateId = template)).andExpect {
                error(400, "ERR-COMMON-01")
                jsonPath("$.error.fields.length()") { value(1) }
                jsonPath("$.error.fields[0].field") { value("type") }
                jsonPath("$.error.fields[0].reason") { isString() }
            }
        }

        assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM app", Int::class.java))
        assertEquals(emptyList(), gitLab.forkRequests)
    }

    @Test
    fun `앱 타입이 정해지지 않은 템플릿이면 templateId 필드로 400을 응답한다`() {
        val otherId = queryForId("INSERT INTO template (name, repo_url) VALUES ('ssr', 'test/ssr') RETURNING template_id")

        createProject(body(type = null, templateId = otherId)).andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[0].field") { value("templateId") }
        }
    }

    @Test
    fun `로그인하지 않았거나 비활성 회원이면 401로 응답한다`() {
        mockMvc
            .post("/api/v1/projects") {
                contentType = MediaType.APPLICATION_JSON
                content = body()
            }.andExpect { error(401, "ERR-COMMON-02") }

        val inactiveId = insertMember("inactive", "INACTIVE")
        createProject(body(), inactiveId).andExpect { error(401, "ERR-COMMON-02") }
    }

    @Test
    fun `도메인 확인은 형식 오류, 예약어, 중복을 구분해 응답한다`() {
        createProject(body()).andExpect { status { isCreated() } }

        checkDomain("new-app").andExpect {
            status { isOk() }
            jsonPath("$.data.available") { value(true) }
            jsonPath("$.data.reason") { value(null) }
            jsonPath("$.data.serviceUrl") { value("https://new-app.gscode.co.kr") }
        }
        checkDomain("Oil").andExpect {
            jsonPath("$.data.available") { value(false) }
            jsonPath("$.data.reason") { value("INVALID_FORMAT") }
            jsonPath("$.data.serviceUrl") { value(null) }
        }
        checkDomain("admin").andExpect { jsonPath("$.data.reason") { value("RESERVED") } }
        checkDomain("oil-stock").andExpect { jsonPath("$.data.reason") { value("DUPLICATED") } }
    }

    @Test
    fun `담당 현업자는 이름과 설명을 바꿀 수 있고 빈 설명은 지운다`() {
        val projectId = createdProjectId()

        updateProject(projectId, """{"name": " 유류 재고 현황 ", "description": "  "}""").andExpect {
            status { isOk() }
            jsonPath("$.data.name") { value("유류 재고 현황") }
            jsonPath("$.data.description") { value(null) }
            jsonPath("$.data.domain") { value("oil-stock") }
            jsonPath("$.data.dataSources.length()") { value(1) }
        }
        assertEquals("유류 재고 현황", jdbcTemplate.queryForObject("SELECT name FROM app WHERE app_id = ?", String::class.java, projectId))

        updateProject(projectId, """{"name": "유류 재고 현황", "description": "주유소별 재고"}""").andExpect {
            status { isOk() }
            jsonPath("$.data.description") { value("주유소별 재고") }
        }
    }

    @Test
    fun `다른 회원은 프로젝트를 고칠 수 없고 관리자는 고칠 수 있다`() {
        val projectId = createdProjectId()
        val otherId = insertMember("other", "ACTIVE")
        val adminId = insertMember("admin", "ACTIVE")
        jdbcTemplate.update("UPDATE member SET role = 'ADMIN' WHERE member_id = ?", adminId)

        updateProject(projectId, """{"name": "남의 앱"}""", otherId).andExpect { error(403, "ERR-COMMON-03") }
        updateProject(projectId, """{"name": "관리자가 고친 앱"}""", adminId).andExpect {
            status { isOk() }
            jsonPath("$.data.name") { value("관리자가 고친 앱") }
        }
    }

    @Test
    fun `바꾼 이름이 다른 앱과 겹치거나 비었으면 거절한다`() {
        val projectId = createdProjectId()
        createProject(body(name = "판매 실적", domain = "sales")).andExpect { status { isCreated() } }

        updateProject(projectId, """{"name": "판매 실적"}""").andExpect { error(409, "ERR-PROJ-02") }
        updateProject(projectId, """{"name": " "}""").andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[0].field") { value("name") }
        }
        updateProject(999999, """{"name": "없는 앱"}""").andExpect { error(404, "ERR-PROJ-01") }
    }

    private fun createdProjectId(): Long {
        createProject(body()).andExpect { status { isCreated() } }
        return checkNotNull(jdbcTemplate.queryForObject("SELECT app_id FROM app WHERE domain = 'oil-stock'", Long::class.java))
    }

    private fun updateProject(
        projectId: Long,
        content: String,
        asMember: Long = memberId,
    ): ResultActionsDsl =
        mockMvc.patch("/api/v1/projects/$projectId") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(asMember))
            contentType = MediaType.APPLICATION_JSON
            this.content = content
        }

    private fun createProject(
        content: String,
        asMember: Long = memberId,
    ): ResultActionsDsl =
        mockMvc.post("/api/v1/projects") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(asMember))
            contentType = MediaType.APPLICATION_JSON
            this.content = content
        }

    private fun checkDomain(domain: String): ResultActionsDsl =
        mockMvc.get("/api/v1/projects/domain-check") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId))
            param("domain", domain)
        }

    /** [type]이 null이면 `type`을 보내지 않습니다. */
    private fun body(
        name: String = "유류 재고 대시보드",
        domain: String = "oil-stock",
        type: String? = "STATIC_WEBSITE",
        templateId: Long = this.templateId,
        dataSourceIds: String = "[$dataSourceId]",
    ): String {
        val typeField = type?.let { "\"type\": \"$it\", " } ?: ""
        return """
            {"name": "$name", "domain": "$domain", $typeField"category": "DASHBOARD", "description": "주유소별 유류 재고를 보는 대시보드",
             "templateId": $templateId, "dataSourceIds": $dataSourceIds}
            """.trimIndent()
    }

    private fun MockMvcResultMatchersDsl.error(
        httpStatus: Int,
        code: String,
    ) {
        status { isEqualTo(httpStatus) }
        jsonPath("$.error.code") { value(code) }
    }

    private fun insertMember(
        name: String,
        status: String,
    ): Long =
        queryForId(
            """
            INSERT INTO member (name, sso_subject, email, status)
            VALUES ('$name', 'sso-$name', '$name@example.com', '$status') RETURNING member_id
            """.trimIndent(),
        )

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))
}
