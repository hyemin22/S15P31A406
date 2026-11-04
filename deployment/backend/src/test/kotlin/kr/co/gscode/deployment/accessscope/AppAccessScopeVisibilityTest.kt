package kr.co.gscode.deployment.accessscope

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import org.hamcrest.Matchers.contains
import org.hamcrest.Matchers.containsInAnyOrder
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import org.springframework.transaction.annotation.Transactional

/**
 * 공개 범위(S15P31A406-418)를 앱 스토어에도 적용합니다(S15P31A406-424). 범위 밖 사용자에게는 목록(PROJ-01)·비슷한 앱(PROJ-07)·
 * 상세(PROJ-02)·즐겨찾기(FAV-01·02)에서 앱이 보이지 않고, 부서·회원 범위 사용자와 담당 현업자·승인자·관리자에게는 보입니다.
 * 비슷한 앱은 지금 열 수 있는 앱만 주므로 승인자·관리자에게도 넓히지 않고, 남의 운영 중이 아닌 앱도 뺍니다(S15P31A406-510).
 * 테스트마다 트랜잭션을 되돌려 DB를 비웁니다.
 */
@IntegrationTest
@Transactional
class AppAccessScopeVisibilityTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
) {
    private var ownerId = 0L
    private var outsiderId = 0L
    private var departmentMemberId = 0L
    private var pickedId = 0L
    private var reviewerId = 0L
    private var adminId = 0L
    private var templateId = 0L
    private var openApp = 0L
    private var limitedApp = 0L
    private var developingApp = 0L

    @BeforeEach
    fun setUp() {
        ownerId = insertMember("owner", department = "영업팀")
        outsiderId = insertMember("outsider", department = "영업팀")
        departmentMemberId = insertMember("finance", department = "재무팀")
        pickedId = insertMember("picked")
        reviewerId = insertMember("reviewer", role = "REVIEWER")
        adminId = insertMember("admin", role = "ADMIN")
        templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('frontend', 'templates/frontend') RETURNING template_id")
        openApp = insertApp("공개 앱", "open-app", "OPERATING")
        limitedApp = insertApp("일부 공개 앱", "limited-app", "OPERATING")
        developingApp = insertApp("만드는 앱", "draft-app", "DEVELOPING")
        insertApproved(openApp, hoursAgo = 2, companyWide = true)
        // 예전에는 사내 전체였다가 가장 최근 승인에서 재무팀과 고른 사용자 한 명으로 좁혔습니다.
        insertApproved(limitedApp, hoursAgo = 5, companyWide = true)
        insertApproved(limitedApp, hoursAgo = 1, companyWide = false, departments = listOf("재무팀"), memberIds = listOf(pickedId))
    }

    @Test
    fun `범위 밖 사용자에게는 목록에서 일부 공개 앱이 빠지고, 운영 중이 아닌 앱은 지금처럼 보인다`() {
        list(outsiderId).andExpect {
            status { isOk() }
            jsonPath("$.totalCount") { value(1) }
            jsonPath("$.data[*].domain") { value(contains("open-app")) }
            jsonPath("$.data[0].accessScope") { value("COMPANY_WIDE") }
        }
        list(outsiderId, "").andExpect { jsonPath("$.data[*].domain") { value(containsInAnyOrder("open-app", "draft-app")) } }
        // 검색어로 정확히 찾아도 나오지 않습니다.
        mockMvc
            .get("/api/v1/projects?keyword=limited") { auth(outsiderId) }
            .andExpect { jsonPath("$.totalCount") { value(0) } }
    }

    @Test
    fun `비슷한 앱 검색은 지금 열 수 있는 앱만 준다 - 남의 개발 중·중지·미공개 앱과 범위 밖 일부 공개 앱은 승인자·관리자에게도 빠진다`() {
        val stoppedApp = insertApp("멈춘 앱", "stopped-app", "STOPPED")
        insertApproved(stoppedApp, hoursAgo = 3, companyWide = true)
        // 운영 중으로 표시돼도 공개 이미지가 없으면 운영 주소가 열리지 않습니다.
        insertApp("이미지 없는 앱", "no-image-app", "OPERATING", deployImage = null)

        listOf(
            outsiderId,
            reviewerId,
            adminId,
        ).forEach { similar(it).andExpect { jsonPath("$.data[*].domain") { value(contains("open-app")) } } }
        listOf(departmentMemberId, pickedId).forEach {
            similar(it).andExpect { jsonPath("$.data[*].domain") { value(contains("open-app", "limited-app")) } }
        }
        // 담당 앱은 만드는 중·중지된 앱도 봅니다.
        similar(ownerId).andExpect {
            jsonPath("$.data[*].domain") { value(contains("open-app", "draft-app", "stopped-app", "no-image-app", "limited-app")) }
            jsonPath("$.truncated") { value(false) }
        }
        mockMvc
            .get("/api/v1/projects/similar?limit=1") { auth(adminId) }
            .andExpect {
                jsonPath("$.data[*].domain") { value(contains("open-app")) }
                jsonPath("$.truncated") { value(false) }
            }
        // 범위 밖이던 사용자가 범위에 들면 바로 보입니다.
        jdbcTemplate.update("UPDATE member SET department = '재무팀' WHERE member_id = ?", outsiderId)
        similar(outsiderId).andExpect { jsonPath("$.data[*].domain") { value(contains("open-app", "limited-app")) } }
    }

    @Test
    fun `부서·회원 범위 사용자와 담당 현업자·승인자·관리자에게는 일부 공개 앱이 일부 공개 배지 값과 함께 보인다`() {
        listOf(departmentMemberId, pickedId, ownerId, reviewerId, adminId).forEach { member ->
            list(member).andExpect {
                jsonPath("$.data[*].domain") { value(contains("open-app", "limited-app")) }
                jsonPath("$.data[0].accessScope") { value("COMPANY_WIDE") }
                jsonPath("$.data[1].accessScope") { value("LIMITED") }
            }
        }
    }

    @Test
    fun `상세는 범위 밖 사용자에게 없는 앱처럼 404이고, 일부 공개 대상은 담당 현업자와 관리자에게만 준다`() {
        detail(outsiderId, limitedApp).andExpect {
            status { isNotFound() }
            jsonPath("$.error.code") { value("ERR-PROJ-01") }
        }
        detail(outsiderId, openApp).andExpect {
            status { isOk() }
            jsonPath("$.data.accessScope") { value("COMPANY_WIDE") }
            jsonPath("$.data.accessScopeTargets") { value(null) }
        }
        listOf(departmentMemberId, pickedId, reviewerId).forEach { member ->
            detail(member, limitedApp).andExpect {
                status { isOk() }
                jsonPath("$.data.accessScope") { value("LIMITED") }
                jsonPath("$.data.accessScopeTargets") { value(null) }
            }
        }
        listOf(ownerId, adminId).forEach { member ->
            detail(member, limitedApp).andExpect {
                status { isOk() }
                jsonPath("$.data.accessScope") { value("LIMITED") }
                jsonPath("$.data.accessScopeTargets.departments[*]") { value(contains("재무팀")) }
                jsonPath("$.data.accessScopeTargets.memberCount") { value(1) }
            }
        }
        // 승인된 적 없는 앱은 사내 전체입니다.
        detail(outsiderId, developingApp).andExpect { jsonPath("$.data.accessScope") { value("COMPANY_WIDE") } }
    }

    @Test
    fun `범위 밖이 된 앱의 즐겨찾기는 숨기고 새로 더할 수 없으며, 범위에 들면 다시 보인다`() {
        listOf(openApp, limitedApp).forEach {
            jdbcTemplate.update("INSERT INTO app_favorite (member_id, app_id) VALUES (?, ?)", outsiderId, it)
        }
        favorites(outsiderId).andExpect {
            jsonPath("$.totalCount") { value(1) }
            jsonPath("$.data[*].domain") { value(contains("open-app")) }
        }
        mockMvc
            .put("/api/v1/favorites/$limitedApp") { auth(outsiderId) }
            .andExpect {
                status { isNotFound() }
                jsonPath("$.error.code") { value("ERR-PROJ-01") }
            }
        mockMvc.put("/api/v1/favorites/$limitedApp") { auth(departmentMemberId) }.andExpect { status { is2xxSuccessful() } }

        jdbcTemplate.update("UPDATE member SET department = '재무팀' WHERE member_id = ?", outsiderId)
        favorites(outsiderId).andExpect { jsonPath("$.data[*].domain") { value(containsInAnyOrder("open-app", "limited-app")) } }
    }

    private fun list(
        memberId: Long,
        status: String = "OPERATING",
    ): ResultActionsDsl = mockMvc.get("/api/v1/projects" + if (status.isEmpty()) "" else "?status=$status") { auth(memberId) }

    private fun similar(memberId: Long): ResultActionsDsl = mockMvc.get("/api/v1/projects/similar") { auth(memberId) }

    private fun detail(
        memberId: Long,
        projectId: Long,
    ): ResultActionsDsl = mockMvc.get("/api/v1/projects/$projectId") { auth(memberId) }

    private fun favorites(memberId: Long): ResultActionsDsl = mockMvc.get("/api/v1/favorites") { auth(memberId) }

    private fun org.springframework.test.web.servlet.MockHttpServletRequestDsl.auth(memberId: Long) {
        header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId))
    }

    /** 운영 중이었던 적이 있는 앱(운영·중지)은 기본으로 공개 이미지가 있습니다. */
    private fun insertApp(
        name: String,
        domain: String,
        status: String,
        deployImage: String? = if (status == "DEVELOPING") null else "gscode/$domain:1",
    ): Long =
        checkNotNull(
            jdbcTemplate.queryForObject(
                """
                INSERT INTO app (name, domain, type, category, status, owner_id, template_id, deploy_image_name)
                VALUES (?, ?, 'STATIC_WEBSITE', 'DASHBOARD', ?::app_status, ?, ?, ?) RETURNING app_id
                """.trimIndent(),
                Long::class.java,
                name,
                domain,
                status,
                ownerId,
                templateId,
                deployImage,
            ),
        )

    private fun insertApproved(
        appId: Long,
        hoursAgo: Int,
        companyWide: Boolean,
        departments: List<String> = emptyList(),
        memberIds: List<Long> = emptyList(),
    ) {
        val id =
            checkNotNull(
                jdbcTemplate.queryForObject(
                    """
                    INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status, closed_at, access_company_wide)
                    VALUES (?, ?, 'gscode/app:1', '변경', 'APPROVED', now() - make_interval(hours => ?), ?) RETURNING publish_request_id
                    """.trimIndent(),
                    Long::class.java,
                    appId,
                    ownerId,
                    hoursAgo,
                    companyWide,
                ),
            )
        departments.forEach { jdbcTemplate.update("INSERT INTO publish_request_access_department VALUES (?, ?)", id, it) }
        memberIds.forEach { jdbcTemplate.update("INSERT INTO publish_request_access_member VALUES (?, ?)", id, it) }
    }

    private fun insertMember(
        name: String,
        role: String = "DEVELOPER",
        department: String? = null,
    ): Long =
        checkNotNull(
            jdbcTemplate.queryForObject(
                """
                INSERT INTO member (name, sso_subject, email, role, department)
                VALUES (?, ?, ?, ?::member_role, ?) RETURNING member_id
                """.trimIndent(),
                Long::class.java,
                name,
                "sso-$name",
                "$name@example.com",
                role,
                department,
            ),
        )

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))
}
