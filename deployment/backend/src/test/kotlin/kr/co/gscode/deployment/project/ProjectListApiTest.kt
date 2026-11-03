package kr.co.gscode.deployment.project

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import org.hamcrest.Matchers.contains
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.transaction.annotation.Transactional

/** PROJ-01 프로젝트 목록, PROJ-08 내 대시보드, TMPL-01 템플릿 목록 통합 테스트입니다. 테스트마다 트랜잭션을 되돌려 DB를 비웁니다. */
@IntegrationTest
@Transactional
class ProjectListApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
) {
    private var ownerId = 0L
    private var otherId = 0L
    private var templateId = 0L

    @BeforeEach
    fun setUp() {
        ownerId = insertMember("owner")
        otherId = insertMember("other")
        templateId =
            queryForId(
                "INSERT INTO template (name, description, repo_url) VALUES ('frontend', '조회 화면', 'test/frontend') RETURNING template_id",
            )
    }

    @Test
    fun `프로젝트 목록은 분류·상태·검색어로 거르고 폐기된 앱은 빼고 보여 준다`() {
        insertApp("유류 재고", "oil-stock", ownerId, status = "OPERATING", description = "재고 현황 대시보드")
        insertApp("출장 신청", "trip-form", otherId, category = "ETC", status = "OPERATING")
        insertApp("판매 실적", "sales", otherId)
        insertApp("폐기된 앱", "old-app", ownerId, status = "DISPOSED")

        list("").andExpect {
            status { isOk() }
            jsonPath("$.totalCount") { value(3) }
            jsonPath("$.page") { value(1) }
            jsonPath("$.data[*].name") { value(contains("유류 재고", "출장 신청", "판매 실적")) }
            jsonPath("$.data[0].owner.name") { value("owner") }
            jsonPath("$.data[0].serviceUrl") { value("https://oil-stock.gscode.co.kr") }
            jsonPath("$.data[0].category") { value("DASHBOARD") }
        }
        list("?status=OPERATING").andExpect { jsonPath("$.data[*].domain") { value(contains("oil-stock", "trip-form")) } }
        list("?status=OPERATING&category=ETC").andExpect { jsonPath("$.data[*].domain") { value(contains("trip-form")) } }
        list("?keyword=대시보드").andExpect { jsonPath("$.data[*].domain") { value(contains("oil-stock")) } }
        list("?keyword=TRIP").andExpect { jsonPath("$.data[*].domain") { value(contains("trip-form")) } }
        list("?status=DISPOSED").andExpect { jsonPath("$.totalCount") { value(0) } }
    }

    @Test
    fun `프로젝트 목록은 앱마다 가장 최근에 승인된 공개 요청의 결정 일시를 마지막 공개 일시로 보여 준다`() {
        val updated = insertApp("유류 재고", "oil-stock", ownerId, status = "OPERATING")
        val fresh = insertApp("출장 신청", "trip-form", ownerId)
        insertPublishRequest(updated, "APPROVED", closedAt = "2026-10-01T10:00:00+09:00")
        insertPublishRequest(updated, "APPROVED", closedAt = "2026-10-20T15:30:00+09:00")
        insertPublishRequest(updated, "REJECTED", closedAt = "2026-10-25T09:00:00+09:00")
        insertPublishRequest(updated, "PENDING")
        insertPublishRequest(fresh, "REJECTED", closedAt = "2026-10-21T09:00:00+09:00")

        list("").andExpect {
            status { isOk() }
            jsonPath("$.data[*].domain") { value(contains("oil-stock", "trip-form")) }
            jsonPath("$.data[0].lastPublishedAt") { value("2026-10-20T15:30:00+09:00") }
            jsonPath("$.data[1].lastPublishedAt") { value(null) }
        }
    }

    @Test
    fun `검색어의 퍼센트와 밑줄은 글자 그대로 찾는다`() {
        insertApp("성과 100%", "rate-app", ownerId)
        insertApp("성과 1000", "plain-app", ownerId)

        search("100%").andExpect { jsonPath("$.data[*].domain") { value(contains("rate-app")) } }
        search("_").andExpect { jsonPath("$.totalCount") { value(0) } }
    }

    /** 쿼리 문자열에 `%`를 직접 쓰면 MockMvc가 한 번 더 인코딩하므로 검색어는 파라미터로 넘깁니다. */
    private fun search(keyword: String): ResultActionsDsl =
        mockMvc.get("/api/v1/projects") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId))
            param("keyword", keyword)
        }

    @Test
    fun `프로젝트 목록은 최신순으로 정렬하고 나눠 볼 수 있다`() {
        insertApp("가 앱", "app-a", ownerId)
        insertApp("나 앱", "app-b", ownerId)
        insertApp("다 앱", "app-c", ownerId)

        list("?sort=LATEST&size=2").andExpect {
            jsonPath("$.totalCount") { value(3) }
            jsonPath("$.data[*].domain") { value(contains("app-c", "app-b")) }
        }
        list("?sort=LATEST&size=2&page=2").andExpect { jsonPath("$.data[*].domain") { value(contains("app-a")) } }
        list("?size=101").andExpect { status { isBadRequest() } }
    }

    @Test
    fun `내 대시보드는 내 앱의 진행 단계와 단계별 개수를 보여 준다`() {
        val developing = insertApp("만드는 중", "app-dev", ownerId)
        val pending = insertApp("승인 대기", "app-pending", ownerId, developImage = "gscode/app-pending:3")
        val updating = insertApp("업데이트 대기", "app-update", ownerId, status = "OPERATING", developImage = "gscode/app-update:5")
        val operating = insertApp("운영 중", "app-op", ownerId, status = "OPERATING")
        insertApp("중지", "app-stop", ownerId, status = "STOPPED")
        insertApp("폐기", "app-gone", ownerId, status = "DISPOSED")
        insertApp("남의 앱", "app-other", otherId)
        insertPublishRequest(pending, "PENDING")
        insertPublishRequest(updating, "APPROVED")
        val latestOfUpdating = insertPublishRequest(updating, "PENDING")
        insertPublishRequest(operating, "APPROVED")
        jdbcTemplate.update("UPDATE app SET repo_url = 'group/app-dev' WHERE app_id = ?", developing)

        mockMvc
            .get("/api/v1/dashboard/me") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.summary.total") { value(5) }
                jsonPath("$.data.summary.projectLimit") { value(5) }
                jsonPath("$.data.summary.developing") { value(1) }
                jsonPath("$.data.summary.pendingReview") { value(2) }
                jsonPath("$.data.summary.operating") { value(1) }
                jsonPath("$.data.summary.stopped") { value(1) }
                jsonPath("$.data.projects[*].domain") { value(contains("app-stop", "app-op", "app-update", "app-pending", "app-dev")) }
                jsonPath("$.data.projects[2].stage") { value("PENDING_REVIEW") }
                jsonPath("$.data.projects[2].status") { value("OPERATING") }
                jsonPath("$.data.projects[2].devDeployed") { value(true) }
                jsonPath("$.data.projects[2].latestPublishRequest.publishRequestId") { value(latestOfUpdating) }
                jsonPath("$.data.projects[2].latestPublishRequest.status") { value("PENDING") }
                jsonPath("$.data.projects[4].stage") { value("DEVELOPING") }
                jsonPath("$.data.projects[4].type") { value("STATIC_WEBSITE") }
                jsonPath("$.data.projects[4].repoUrl") { value("group/app-dev") }
                jsonPath("$.data.projects[4].devDeployed") { value(false) }
                jsonPath("$.data.projects[4].latestPublishRequest") { value(null) }
                jsonPath("$.data.projects[4].devServiceUrl") { value("https://app-dev.dev.gscode.co.kr") }
            }
    }

    @Test
    fun `앱이 없으면 대시보드의 개수가 모두 0이다`() {
        jdbcTemplate.update("UPDATE member SET project_limit = 8 WHERE member_id = ?", otherId)
        mockMvc
            .get("/api/v1/dashboard/me") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(otherId)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.summary.total") { value(0) }
                jsonPath("$.data.summary.projectLimit") { value(8) }
                jsonPath("$.data.projects.length()") { value(0) }
            }
    }

    @Test
    fun `템플릿 목록은 지원 중인 템플릿만 등록 순으로 보여 준다`() {
        queryForId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'test/fullstack') RETURNING template_id")
        queryForId("INSERT INTO template (name, repo_url, status) VALUES ('legacy', 'test/legacy', 'DEPRECATED') RETURNING template_id")

        mockMvc
            .get("/api/v1/templates") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data[*].name") { value(contains("frontend", "fullstack")) }
                jsonPath("$.data[0].templateId") { value(templateId) }
                jsonPath("$.data[0].description") { value("조회 화면") }
                jsonPath("$.data[1].description") { value(null) }
            }
    }

    @Test
    fun `로그인하지 않으면 목록과 대시보드, 템플릿을 볼 수 없다`() {
        listOf("/api/v1/projects", "/api/v1/dashboard/me", "/api/v1/templates").forEach { path ->
            mockMvc.get(path).andExpect { status { isUnauthorized() } }
        }
    }

    private fun list(query: String): ResultActionsDsl =
        mockMvc.get("/api/v1/projects$query") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId)) }

    /** 앱을 만듭니다. 만든 순서를 정렬로 확인하려고 생성일시를 1분씩 늦춥니다. */
    private fun insertApp(
        name: String,
        domain: String,
        ownerId: Long,
        category: String = "DASHBOARD",
        status: String = "DEVELOPING",
        description: String? = null,
        developImage: String? = null,
    ): Long =
        checkNotNull(
            jdbcTemplate.queryForObject(
                """
                INSERT INTO app (name, domain, type, category, status, description, owner_id, template_id, develop_image_name, created_at)
                VALUES (?, ?, 'STATIC_WEBSITE', ?::app_category, ?::app_status, ?, ?, ?, ?,
                        now() + (SELECT count(*) FROM app) * interval '1 minute')
                RETURNING app_id
                """.trimIndent(),
                Long::class.java,
                name,
                domain,
                category,
                status,
                description,
                ownerId,
                templateId,
                developImage,
            ),
        )

    private fun insertPublishRequest(
        appId: Long,
        status: String,
        closedAt: String? = null,
    ): Long =
        checkNotNull(
            jdbcTemplate.queryForObject(
                """
                INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status, closed_at)
                VALUES (?, ?, 'gscode/app:1', '변경', ?::publish_request_status, ?::timestamptz) RETURNING publish_request_id
                """.trimIndent(),
                Long::class.java,
                appId,
                ownerId,
                status,
                closedAt,
            ),
        )

    private fun insertMember(name: String): Long =
        queryForId(
            """
            INSERT INTO member (name, sso_subject, email)
            VALUES ('$name', 'sso-$name', '$name@example.com') RETURNING member_id
            """.trimIndent(),
        )

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))
}
