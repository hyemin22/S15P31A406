package kr.co.gscode.deployment.project

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.transaction.annotation.Transactional

@IntegrationTest
@Transactional
class SimilarProjectApiTest(
    @Autowired private val mvc: MockMvc,
    @Autowired private val jdbc: JdbcTemplate,
) {
    private var memberId = 0L
    private var sourceId = 0L

    @BeforeEach
    fun setUp() {
        memberId =
            id(
                "INSERT INTO member (name,sso_subject,email) VALUES ('검색','search','search@example.com') RETURNING member_id",
            )
        val template = id("INSERT INTO template (name,repo_url) VALUES ('frontend','templates/frontend') RETURNING template_id")
        sourceId =
            id(
                "INSERT INTO data_source (target,key,display_name,permission) VALUES ('SHARED_RDBMS','sales','매출',ARRAY['READ']::data_source_permission[]) RETURNING data_source_id",
            )
        for (index in 1..3) {
            val app =
                id(
                    "INSERT INTO app (name,type,category,owner_id,template_id,domain,description,status) VALUES ('매출 $index','STATIC_WEBSITE','DASHBOARD',$memberId,$template,'sales-$index','매출 분석','${if (index == 3) "DISPOSED" else "DEVELOPING"}') RETURNING app_id",
                )
            if (index == 1) jdbc.update("INSERT INTO app_data_source (app_id,data_source_id) VALUES (?,?)", app, sourceId)
        }
    }

    @Test
    fun `유사 검색은 폐기 앱을 빼고 상한과 데이터 소스 필터를 적용한다`() {
        mvc
            .get(
                "/api/v1/projects/similar?keyword=매출&limit=1",
            ) { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.length()") { value(1) }
                jsonPath("$.truncated") { value(true) }
                jsonPath("$.data[0].name") { value("매출 1") }
            }
        mvc
            .get("/api/v1/projects/similar?keyword=매출&dataSourceId=$sourceId") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId))
            }.andExpect {
                status { isOk() }
                jsonPath("$.data.length()") { value(1) }
                jsonPath("$.truncated") { value(false) }
            }
        mvc
            .get("/api/v1/projects/similar?keyword=매출&category=ETC") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId))
            }.andExpect {
                status { isOk() }
                jsonPath("$.data") { isEmpty() }
            }
        mvc.get("/api/v1/projects/similar?keyword=%25") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId)) }.andExpect {
            status { isOk() }
            jsonPath("$.data") { isEmpty() }
        }
        mvc.get("/api/v1/projects/similar").andExpect { status { isUnauthorized() } }
    }

    private fun id(sql: String) = checkNotNull(jdbc.queryForObject(sql, Long::class.java))
}
