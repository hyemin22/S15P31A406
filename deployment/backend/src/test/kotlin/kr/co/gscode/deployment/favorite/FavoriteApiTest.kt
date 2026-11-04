package kr.co.gscode.deployment.favorite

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
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals

/** FAV-01~03 앱 즐겨찾기와 PROJ-01·02의 `favorite` 통합 테스트입니다. 테스트마다 트랜잭션을 되돌려 DB를 비웁니다. */
@IntegrationTest
@Transactional
class FavoriteApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
) {
    private var meId = 0L
    private var otherId = 0L
    private var templateId = 0L

    @BeforeEach
    fun setUp() {
        meId = insertMember("me")
        otherId = insertMember("other")
        templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('frontend', 'test/frontend') RETURNING template_id")
    }

    @Test
    fun `추가와 해제는 여러 번 불러도 결과가 같고 처음 즐겨찾기한 일시를 지킨다`() {
        val app = insertApp("유류 재고", "oil-stock")

        add(app).andExpect { status { isNoContent() } }
        val first = jdbcTemplate.queryForObject("SELECT created_at FROM app_favorite", java.time.OffsetDateTime::class.java)
        add(app).andExpect { status { isNoContent() } }

        assertEquals(1L, count())
        assertEquals(first, jdbcTemplate.queryForObject("SELECT created_at FROM app_favorite", java.time.OffsetDateTime::class.java))
        remove(app).andExpect { status { isNoContent() } }
        remove(app).andExpect { status { isNoContent() } }
        remove(999_999).andExpect { status { isNoContent() } }
        assertEquals(0L, count())
    }

    @Test
    fun `즐겨찾기는 본인 것만 보고 바꾼다`() {
        val mine = insertApp("유류 재고", "oil-stock")
        val theirs = insertApp("출장 신청", "trip-form")
        add(mine)
        add(theirs, otherId)
        add(mine, otherId)

        list("").andExpect {
            status { isOk() }
            jsonPath("$.totalCount") { value(1) }
            jsonPath("$.data[*].domain") { value(contains("oil-stock")) }
        }
        remove(mine)
        list("", otherId).andExpect { jsonPath("$.data[*].domain") { value(contains("oil-stock", "trip-form")) } }
        mockMvc.get("/api/v1/favorites").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `목록은 운영 환경 최근 30일 조회수가 많은 순이고 같으면 이름순이다`() {
        val quiet = insertApp("다 앱", "app-c")
        val popular = insertApp("가 앱", "app-a")
        val tieB = insertApp("나 앱", "app-b")
        val tieA = insertApp("라 앱", "app-d")
        listOf(quiet, popular, tieB, tieA).forEach { add(it) }
        // 가 앱: 운영 3회(오늘·어제 같은 사람, 다른 사람). 확인용(DEV)과 30일 전 접속은 세지 않습니다.
        insertAccess(popular, "PROD", meId, 0)
        insertAccess(popular, "PROD", meId, 1)
        insertAccess(popular, "PROD", otherId, 29)
        insertAccess(popular, "DEV", otherId, 0)
        insertAccess(quiet, "PROD", meId, 30)
        insertAccess(quiet, "DEV", meId, 0)
        insertAccess(tieB, "PROD", meId, 3)
        insertAccess(tieA, "PROD", otherId, 5)

        list("").andExpect {
            status { isOk() }
            jsonPath("$.data[*].name") { value(contains("가 앱", "나 앱", "라 앱", "다 앱")) }
            jsonPath("$.data[*].viewCount") { value(contains(3, 1, 1, 0)) }
            jsonPath("$.data[0].projectId") { value(popular) }
            jsonPath("$.data[0].serviceUrl") { value("https://app-a.gscode.co.kr") }
            jsonPath("$.data[0].category") { value("DASHBOARD") }
            jsonPath("$.data[0].favoritedAt") { exists() }
        }
        list("?size=2&page=2").andExpect {
            jsonPath("$.totalCount") { value(4) }
            jsonPath("$.page") { value(2) }
            jsonPath("$.data[*].name") { value(contains("라 앱", "다 앱")) }
        }
        list("?size=101").andExpect { status { isBadRequest() } }
    }

    @Test
    fun `검색어는 이름과 도메인에서 대소문자 없이 찾고 퍼센트와 밑줄은 글자 그대로 찾는다`() {
        listOf(insertApp("유류 재고", "oil-stock"), insertApp("출장 신청", "trip-form"), insertApp("성과 100%", "rate-app"))
            .forEach { add(it) }

        search("TRIP").andExpect { jsonPath("$.data[*].domain") { value(contains("trip-form")) } }
        search("재고").andExpect { jsonPath("$.data[*].domain") { value(contains("oil-stock")) } }
        search("100%").andExpect {
            jsonPath("$.totalCount") { value(1) }
            jsonPath("$.data[*].domain") { value(contains("rate-app")) }
        }
        search("_").andExpect { jsonPath("$.totalCount") { value(0) } }
    }

    @Test
    fun `운영 중이 아닌 앱은 더할 수 없고, 운영을 멈춘 앱은 목록에서 숨겼다가 다시 운영하면 보여 준다`() {
        val developing = insertApp("만드는 중", "app-dev", status = "DEVELOPING")
        val disposed = insertApp("폐기", "app-gone", status = "DISPOSED")
        val stopping = insertApp("곧 중지", "app-stop")

        add(developing).andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-FAV-01") }
        }
        add(disposed).andExpect {
            status { isNotFound() }
            jsonPath("$.error.code") { value("ERR-PROJ-01") }
        }
        add(999_999).andExpect { status { isNotFound() } }

        add(stopping)
        setStatus(stopping, "STOPPED")
        list("").andExpect { jsonPath("$.totalCount") { value(0) } }
        setStatus(stopping, "OPERATING")
        list("").andExpect { jsonPath("$.data[*].domain") { value(contains("app-stop")) } }
        setStatus(stopping, "ARCHIVED")
        remove(stopping).andExpect { status { isNoContent() } }
        assertEquals(0L, count())
    }

    @Test
    fun `프로젝트 목록과 상세는 요청한 사람의 즐겨찾기 여부를 알려 준다`() {
        val favorite = insertApp("가 앱", "app-a")
        insertApp("나 앱", "app-b")
        add(favorite)

        mockMvc
            .get("/api/v1/projects?status=OPERATING") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(meId)) }
            .andExpect { jsonPath("$.data[*].favorite") { value(contains(true, false)) } }
        mockMvc
            .get("/api/v1/projects/$favorite") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(meId)) }
            .andExpect { jsonPath("$.data.favorite") { value(true) } }
        mockMvc
            .get("/api/v1/projects/$favorite") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(otherId)) }
            .andExpect { jsonPath("$.data.favorite") { value(false) } }
        // 비슷한 앱은 운영 주소가 열린(공개 이미지가 있는) 남의 앱만 줍니다.
        jdbcTemplate.update("UPDATE app SET deploy_image_name = 'gscode/' || domain || ':1'")
        mockMvc
            .get("/api/v1/projects/similar?keyword=app") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(meId)) }
            .andExpect { jsonPath("$.data[*].favorite") { value(contains(true, false)) } }
    }

    @Test
    fun `회원이나 앱 행을 지우면 즐겨찾기도 함께 지운다`() {
        val app = insertApp("유류 재고", "oil-stock")
        val leaving = insertMember("leaving")
        add(app)
        add(app, leaving)

        jdbcTemplate.update("DELETE FROM member WHERE member_id = ?", leaving)
        assertEquals(1L, count())
        jdbcTemplate.update("DELETE FROM app WHERE app_id = ?", app)
        assertEquals(0L, count())
    }

    private fun add(
        appId: Long,
        memberId: Long = meId,
    ): ResultActionsDsl = mockMvc.put("/api/v1/favorites/$appId") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId)) }

    private fun remove(
        appId: Long,
        memberId: Long = meId,
    ): ResultActionsDsl =
        mockMvc.delete("/api/v1/favorites/$appId") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId)) }

    private fun list(
        query: String,
        memberId: Long = meId,
    ): ResultActionsDsl = mockMvc.get("/api/v1/favorites$query") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId)) }

    /** 쿼리 문자열에 `%`를 직접 쓰면 MockMvc가 한 번 더 인코딩하므로 검색어는 파라미터로 넘깁니다. */
    private fun search(keyword: String): ResultActionsDsl =
        mockMvc.get("/api/v1/favorites") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(meId))
            param("keyword", keyword)
        }

    private fun count(): Long = checkNotNull(jdbcTemplate.queryForObject("SELECT count(*) FROM app_favorite", Long::class.java))

    private fun insertApp(
        name: String,
        domain: String,
        status: String = "OPERATING",
    ): Long =
        checkNotNull(
            jdbcTemplate.queryForObject(
                """
                INSERT INTO app (name, domain, type, category, status, owner_id, template_id)
                VALUES (?, ?, 'STATIC_WEBSITE', 'DASHBOARD', ?::app_status, ?, ?) RETURNING app_id
                """.trimIndent(),
                Long::class.java,
                name,
                domain,
                status,
                otherId,
                templateId,
            ),
        )

    private fun setStatus(
        appId: Long,
        status: String,
    ) {
        jdbcTemplate.update("UPDATE app SET status = ?::app_status WHERE app_id = ?", status, appId)
    }

    /** [daysAgo]일 전(KST)에 [memberId]가 앱을 연 기록을 남깁니다. 인증 서버가 남기는 행과 같습니다. */
    private fun insertAccess(
        appId: Long,
        env: String,
        memberId: Long,
        daysAgo: Int,
    ) {
        jdbcTemplate.update(
            """
            INSERT INTO app_daily_access (app_id, env, member_id, access_date, last_accessed_at)
            VALUES (?, ?::app_env, ?, (CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Seoul')::date - ?, CURRENT_TIMESTAMP)
            """.trimIndent(),
            appId,
            env,
            memberId,
            daysAgo,
        )
    }

    private fun insertMember(name: String): Long =
        queryForId(
            """
            INSERT INTO member (name, sso_subject, email)
            VALUES ('$name', 'sso-$name', '$name@example.com') RETURNING member_id
            """.trimIndent(),
        )

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))
}
