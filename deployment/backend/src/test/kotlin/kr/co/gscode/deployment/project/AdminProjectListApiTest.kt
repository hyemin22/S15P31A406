package kr.co.gscode.deployment.project

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import org.hamcrest.Matchers.contains
import org.hamcrest.Matchers.nullValue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MockMvcResultMatchersDsl
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.transaction.annotation.Transactional

/** PROJ-11 관리자 전체 앱 목록 통합 테스트입니다. 테스트마다 트랜잭션을 되돌려 DB를 비웁니다. */
@IntegrationTest
@Transactional
class AdminProjectListApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
) {
    private var adminId = 0L
    private var developerId = 0L
    private var otherId = 0L
    private var templateId = 0L

    @BeforeEach
    fun setUp() {
        adminId = insertMember("관리자", "ADMIN")
        developerId = insertMember("김현업", "DEVELOPER")
        otherId = insertMember("박담당", "DEVELOPER")
        templateId =
            queryForId("INSERT INTO template (name, repo_url) VALUES ('frontend', 'test/frontend') RETURNING template_id")
    }

    @Test
    fun `관리자는 담당 현업자와 상관없이 폐기되지 않은 앱을 모두 보고 진행 단계를 함께 본다`() {
        insertApp("만드는 중", "app-dev", developerId, developImage = "gscode/app-dev:1")
        val pending = insertApp("승인 대기", "app-pending", otherId, developImage = "gscode/app-pending:1")
        val updating = insertApp("업데이트 대기", "app-update", otherId, status = "OPERATING")
        insertApp("운영 중", "app-op", developerId, status = "OPERATING", category = "ETC")
        insertApp("보관", "app-archived", otherId, status = "ARCHIVED")
        insertApp("폐기", "app-gone", developerId, status = "DISPOSED")
        insertPublishRequest(pending, "PENDING")
        insertPublishRequest(updating, "APPROVED")
        insertPublishRequest(updating, "PENDING")

        list("").andExpect {
            status { isOk() }
            jsonPath("$.totalCount") { value(5) }
            jsonPath("$.page") { value(1) }
            // 기본 정렬은 최근 변경순입니다.
            jsonPath("$.data[*].domain") { value(contains("app-archived", "app-op", "app-update", "app-pending", "app-dev")) }
            jsonPath("$.data[0].stage") { value("STOPPED") }
            jsonPath("$.data[0].status") { value("ARCHIVED") }
            jsonPath("$.data[1].stage") { value("OPERATING") }
            jsonPath("$.data[1].category") { value("ETC") }
            jsonPath("$.data[2].stage") { value("PENDING_REVIEW") }
            jsonPath("$.data[2].status") { value("OPERATING") }
            jsonPath("$.data[3].stage") { value("PENDING_REVIEW") }
            jsonPath("$.data[3].owner.name") { value("박담당") }
            jsonPath("$.data[4].stage") { value("DEVELOPING") }
            jsonPath("$.data[4].devDeployed") { value(true) }
            jsonPath("$.data[4].owner.memberId") { value(developerId) }
            jsonPath("$.data[4].updatedAt") { exists() }
        }
    }

    @Test
    fun `저장소가 있으면 경로와 웹 주소를, 없으면 null을 준다`() {
        insertApp("저장소 없음", "app-norepo", developerId)
        insertApp("저장소 있음", "app-repo", developerId, repoUrl = "gscode-apps/app-repo")

        list("?sort=NAME").andExpect {
            jsonPath("$.data[*].domain") { value(contains("app-norepo", "app-repo")) }
            jsonPath("$.data[0].repoUrl") { value(nullValue()) }
            jsonPath("$.data[0].repoWebUrl") { value(nullValue()) }
            jsonPath("$.data[1].repoUrl") { value("gscode-apps/app-repo") }
            jsonPath("$.data[1].repoWebUrl") { value("https://gitlab.example.com/gscode-apps/app-repo") }
        }
    }

    @Test
    fun `진행 단계와 분류로 거른다`() {
        insertApp("만드는 중", "app-dev", developerId)
        val pending = insertApp("승인 대기", "app-pending", otherId)
        val updating = insertApp("업데이트 대기", "app-update", otherId, status = "OPERATING")
        insertApp("운영 중", "app-op", developerId, status = "OPERATING", category = "ETC")
        val stopped = insertApp("중지", "app-stop", otherId, status = "STOPPED")
        insertApp("보관", "app-archived", otherId, status = "ARCHIVED")
        insertPublishRequest(pending, "PENDING")
        insertPublishRequest(updating, "PENDING")
        // 중지된 앱은 승인 대기 요청이 남아 있어도 중지로 봅니다.
        insertPublishRequest(stopped, "PENDING")

        list("?stage=DEVELOPING").andExpect { jsonPath("$.data[*].domain") { value(contains("app-dev")) } }
        list("?stage=PENDING_REVIEW&sort=NAME").andExpect {
            jsonPath("$.data[*].domain") { value(contains("app-pending", "app-update")) }
        }
        list("?stage=OPERATING").andExpect { jsonPath("$.data[*].domain") { value(contains("app-op")) } }
        list("?stage=STOPPED&sort=NAME").andExpect {
            jsonPath("$.data[*].domain") { value(contains("app-archived", "app-stop")) }
            jsonPath("$.data[1].stage") { value("STOPPED") }
        }
        list("?category=ETC").andExpect { jsonPath("$.data[*].domain") { value(contains("app-op")) } }
        list("?stage=OPERATING&category=DASHBOARD").andExpect { jsonPath("$.totalCount") { value(0) } }
        list("?stage=UNKNOWN").andExpect { error(400, "ERR-COMMON-01") }
    }

    @Test
    fun `검색어는 이름·도메인·담당 현업자 이름에서 찾고 퍼센트는 글자 그대로 찾는다`() {
        insertApp("유류 재고", "oil-stock", developerId, description = "박담당 요청")
        insertApp("출장 신청", "trip-form", otherId)
        insertApp("성과 100%", "rate-app", developerId)

        search("박담당").andExpect { jsonPath("$.data[*].domain") { value(contains("trip-form")) } }
        search("TRIP").andExpect { jsonPath("$.data[*].domain") { value(contains("trip-form")) } }
        search("유류").andExpect { jsonPath("$.data[*].domain") { value(contains("oil-stock")) } }
        search("100%").andExpect { jsonPath("$.data[*].domain") { value(contains("rate-app")) } }
        search("_").andExpect { jsonPath("$.totalCount") { value(0) } }
    }

    @Test
    fun `이름순·최근 변경순으로 정렬하고 나눠 볼 수 있다`() {
        val first = insertApp("다 앱", "app-c", developerId)
        insertApp("가 앱", "app-a", developerId)
        insertApp("나 앱", "app-b", developerId)
        // 가장 먼저 만든 앱을 가장 최근에 고칩니다.
        jdbcTemplate.update("UPDATE app SET updated_at = now() + interval '1 hour' WHERE app_id = ?", first)

        list("?size=2").andExpect {
            jsonPath("$.totalCount") { value(3) }
            jsonPath("$.data[*].domain") { value(contains("app-c", "app-b")) }
        }
        list("?size=2&page=2").andExpect { jsonPath("$.data[*].domain") { value(contains("app-a")) } }
        list("?sort=NAME").andExpect { jsonPath("$.data[*].domain") { value(contains("app-a", "app-b", "app-c")) } }
        list("?size=101").andExpect { error(400, "ERR-COMMON-01") }
        list("?page=0").andExpect { error(400, "ERR-COMMON-01") }
    }

    @Test
    fun `관리자가 아니면 403이고 로그인하지 않으면 401이다`() {
        val reviewerId = insertMember("승인자", "REVIEWER")

        listOf(developerId, reviewerId).forEach { memberId ->
            mockMvc
                .get("/api/v1/admin/projects") { header(HttpHeaders.AUTHORIZATION, bearer(memberId)) }
                .andExpect { error(403, "ERR-COMMON-03") }
        }
        mockMvc.get("/api/v1/admin/projects").andExpect { error(401, "ERR-COMMON-02") }
    }

    @Test
    fun `토큰의 역할이 관리자여도 DB의 현재 역할이 관리자가 아니면 403이다`() {
        mockMvc
            .get("/api/v1/admin/projects") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(developerId, setOf(PlatformRole.ADMIN)))
            }.andExpect { error(403, "ERR-COMMON-03") }
    }

    private fun list(query: String): ResultActionsDsl =
        mockMvc.get("/api/v1/admin/projects$query") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }

    /** 쿼리 문자열에 `%`를 직접 쓰면 MockMvc가 한 번 더 인코딩하므로 검색어는 파라미터로 넘깁니다. */
    private fun search(keyword: String): ResultActionsDsl =
        mockMvc.get("/api/v1/admin/projects") {
            header(HttpHeaders.AUTHORIZATION, bearer(adminId))
            param("keyword", keyword)
        }

    private fun bearer(memberId: Long): String {
        val role = jdbcTemplate.queryForObject("SELECT role::text FROM member WHERE member_id = ?", String::class.java, memberId)
        return TestPlatformJwts.bearer(memberId, setOf(PlatformRole.valueOf(checkNotNull(role))))
    }

    private fun MockMvcResultMatchersDsl.error(
        httpStatus: Int,
        code: String,
    ) {
        status { isEqualTo(httpStatus) }
        jsonPath("$.error.code") { value(code) }
    }

    /** 앱을 만듭니다. 만든 순서를 정렬로 확인하려고 생성·수정일시를 1분씩 늦춥니다. */
    private fun insertApp(
        name: String,
        domain: String,
        ownerId: Long,
        category: String = "DASHBOARD",
        status: String = "DEVELOPING",
        description: String? = null,
        developImage: String? = null,
        repoUrl: String? = null,
    ): Long =
        checkNotNull(
            jdbcTemplate.queryForObject(
                """
                INSERT INTO app (name, domain, type, category, status, description, owner_id, template_id, develop_image_name,
                                 repo_url, created_at, updated_at)
                VALUES (?, ?, 'STATIC_WEBSITE', ?::app_category, ?::app_status, ?, ?, ?, ?, ?,
                        now() + (SELECT count(*) FROM app) * interval '1 minute',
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
                repoUrl,
            ),
        )

    private fun insertPublishRequest(
        appId: Long,
        status: String,
    ): Long =
        checkNotNull(
            jdbcTemplate.queryForObject(
                """
                INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status)
                VALUES (?, ?, 'gscode/app:1', '변경', ?::publish_request_status) RETURNING publish_request_id
                """.trimIndent(),
                Long::class.java,
                appId,
                developerId,
                status,
            ),
        )

    private fun insertMember(
        name: String,
        role: String,
    ): Long =
        queryForId(
            """
            INSERT INTO member (name, sso_subject, employee_no, email, role)
            VALUES ('$name', 'sso-$name', 'EMP-$name', '$name@example.com', '$role') RETURNING member_id
            """.trimIndent(),
        )

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))
}
