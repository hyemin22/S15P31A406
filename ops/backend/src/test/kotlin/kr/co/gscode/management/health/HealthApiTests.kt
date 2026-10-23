package kr.co.gscode.management.health

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.management.OpsIntegrationTest
import org.hamcrest.Matchers.endsWith
import org.hamcrest.Matchers.nullValue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import java.time.OffsetDateTime

/** OPS-02 헬스 조회(기능 명세서 0.4·9.1.4)를 실제 PostgreSQL과 플랫폼 JWT로 검증합니다. 헬스 행은 헬스체크가 남긴 것처럼 직접 넣습니다. */
class HealthApiTests : OpsIntegrationTest() {
    @Autowired
    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    private val checkedAt = OffsetDateTime.parse("2026-10-22T14:02:00+09:00")
    private var adminId = 0L
    private var reviewerId = 0L
    private var ownerId = 0L
    private var otherDeveloperId = 0L
    private var templateId = 0L

    @BeforeEach
    fun setUp() {
        jdbcTemplate.execute("TRUNCATE app_health, lifecycle_event, notification, app, template, member RESTART IDENTITY CASCADE")
        adminId = insertMember("ADMIN", "admin")
        reviewerId = insertMember("REVIEWER", "reviewer")
        ownerId = insertMember("DEVELOPER", "owner")
        otherDeveloperId = insertMember("DEVELOPER", "other")
        templateId =
            insertReturningId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
    }

    @Nested
    inner class Health {
        @Test
        fun `배포가 있는 환경을 PROD, DEV 순으로 주고 앱 단위 헬스는 PROD를 따른다`() {
            val appId = insertApp("sales", dev = true, prod = true)
            insertHealth(appId, "PROD", "UNHEALTHY", consecutiveFailures = 4)
            insertHealth(appId, "DEV", "HEALTHY")

            get(appId, adminId)
                .andExpect {
                    status { isOk() }
                    jsonPath("$.data.projectId") { value(appId) }
                    jsonPath("$.data.type") { value("FE_BE_DB") }
                    jsonPath("$.data.appHealth") { value("UNHEALTHY") }
                    jsonPath("$.data.environments[0].env") { value("PROD") }
                    jsonPath("$.data.environments[0].health") { value("UNHEALTHY") }
                    jsonPath("$.data.environments[0].consecutiveFailures") { value(4) }
                    jsonPath("$.data.environments[0].lastCheckedAt") { value(endsWith("+09:00")) }
                    jsonPath("$.data.environments[0].startingUntil") { value(nullValue()) }
                    jsonPath("$.data.environments[1].env") { value("DEV") }
                    jsonPath("$.data.environments[1].health") { value("HEALTHY") }
                }
        }

        @Test
        fun `PROD가 없으면 DEV가 앱 단위 헬스다`() {
            val appId = insertApp("sales", dev = true)
            insertHealth(appId, "DEV", "UNHEALTHY")

            get(appId, adminId).andExpect {
                jsonPath("$.data.appHealth") { value("UNHEALTHY") }
                jsonPath("$.data.environments.length()") { value(1) }
            }
        }

        @Test
        fun `기동 중이면 기동 유예가 끝나는 시각을 준다`() {
            val appId = insertApp("sales", prod = true)
            insertHealth(appId, "PROD", "STARTING", startingSince = checkedAt)

            get(appId, adminId).andExpect {
                jsonPath("$.data.appHealth") { value("STARTING") }
                jsonPath("$.data.environments[0].startingUntil") { value("2026-10-22T14:07:00+09:00") }
            }
        }

        @Test
        fun `배포 직후 아직 검사하지 않은 환경은 기동 중이다`() {
            val appId = insertApp("sales", prod = true)

            get(appId, adminId).andExpect {
                jsonPath("$.data.environments[0].health") { value("STARTING") }
                jsonPath("$.data.environments[0].lastCheckedAt") { value(nullValue()) }
            }
        }

        @Test
        fun `배포가 없는 앱은 환경이 없고 해당 없음이다`() {
            val appId = insertApp("sales")

            get(appId, adminId).andExpect {
                jsonPath("$.data.appHealth") { value("NOT_APPLICABLE") }
                jsonPath("$.data.environments.length()") { value(0) }
            }
        }

        @Test
        fun `정적 앱은 검사하지 않아 해당 없음이다`() {
            val appId = insertApp("site", type = "STATIC_WEBSITE", prod = true)

            get(appId, adminId).andExpect {
                jsonPath("$.data.appHealth") { value("NOT_APPLICABLE") }
                jsonPath("$.data.environments[0].health") { value("NOT_APPLICABLE") }
            }
        }

        @Test
        fun `중지된 앱은 해당 없음이고 마지막 정상 시각은 남긴다`() {
            val appId = insertApp("sales", status = "STOPPED", prod = true)
            insertHealth(appId, "PROD", "HEALTHY")

            get(appId, adminId).andExpect {
                jsonPath("$.data.appHealth") { value("NOT_APPLICABLE") }
                jsonPath("$.data.environments[0].lastHealthyAt") { value(endsWith("+09:00")) }
            }
        }

        @Test
        fun `중지 작업 중에는 해당 없음이고 재시작 작업 중에는 저장된 헬스를 준다`() {
            val stopping = insertApp("stopping", prod = true)
            insertHealth(stopping, "PROD", "HEALTHY")
            insertEvent(stopping, "STOP_STARTED")
            val restarting = insertApp("restarting", status = "STOPPED", prod = true)
            insertHealth(restarting, "PROD", "STARTING", startingSince = checkedAt)
            insertEvent(restarting, "RESTART_STARTED")

            get(stopping, adminId).andExpect { jsonPath("$.data.appHealth") { value("NOT_APPLICABLE") } }
            get(restarting, adminId).andExpect { jsonPath("$.data.appHealth") { value("STARTING") } }
        }
    }

    @Nested
    inner class Permission {
        @Test
        fun `승인자와 그 앱의 담당자는 조회할 수 있다`() {
            val appId = insertApp("sales", prod = true)

            get(appId, reviewerId).andExpect { status { isOk() } }
            get(appId, ownerId).andExpect { status { isOk() } }
        }

        @Test
        fun `다른 현업자는 403이다`() {
            val appId = insertApp("sales", prod = true)

            get(appId, otherDeveloperId).andExpect {
                status { isForbidden() }
                jsonPath("$.error.code") { value("ERR-COMMON-03") }
            }
        }

        @Test
        fun `앱이 없으면 ERR-PROJ-01이다`() {
            get(999, adminId).andExpect {
                status { isNotFound() }
                jsonPath("$.error.code") { value("ERR-PROJ-01") }
            }
        }

        @Test
        fun `퇴사한 담당자는 403이다`() {
            val appId = insertApp("sales", prod = true)
            jdbcTemplate.update("UPDATE member SET status = 'INACTIVE' WHERE member_id = ?", ownerId)

            get(appId, ownerId).andExpect { status { isForbidden() } }
        }
    }

    private fun get(
        appId: Long,
        memberId: Long,
    ) = mockMvc.get("/api/v1/services/$appId/health") {
        header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId, setOf(PlatformRole.ADMIN)))
    }

    private fun insertReturningId(
        sql: String,
        vararg args: Any?,
    ): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java, *args))

    private fun insertMember(
        role: String,
        name: String,
    ): Long =
        insertReturningId(
            "INSERT INTO member (name, sso_subject, employee_no, email, role) VALUES (?, ?, ?, ?, ?::member_role) RETURNING member_id",
            name,
            "sso-$name",
            "E-$name",
            "$name@example.com",
            role,
        )

    private fun insertApp(
        domain: String,
        status: String = "OPERATING",
        type: String = "FE_BE_DB",
        dev: Boolean = false,
        prod: Boolean = false,
    ): Long =
        insertReturningId(
            "INSERT INTO app (name, type, category, owner_id, template_id, status, domain, develop_image_name, deploy_image_name) " +
                "VALUES (?, ?::app_type, 'DASHBOARD', ?, ?, ?::app_status, ?, ?, ?) RETURNING app_id",
            "앱-$domain",
            type,
            ownerId,
            templateId,
            status,
            domain,
            if (dev) "$domain:dev" else null,
            if (prod) "$domain:v1" else null,
        )

    private fun insertHealth(
        appId: Long,
        env: String,
        health: String,
        consecutiveFailures: Int = 0,
        startingSince: OffsetDateTime? = null,
    ) {
        jdbcTemplate.update(
            "INSERT INTO app_health " +
                "(app_id, env, health, consecutive_failures, starting_since, last_checked_at, last_healthy_at, changed_at) " +
                "VALUES (?, ?::app_env, ?::app_health_status, ?, ?, ?, ?, ?)",
            appId,
            env,
            health,
            consecutiveFailures,
            startingSince,
            checkedAt,
            checkedAt.minusMinutes(2),
            checkedAt.minusMinutes(1),
        )
    }

    private fun insertEvent(
        appId: Long,
        type: String,
    ) {
        jdbcTemplate.update(
            "INSERT INTO lifecycle_event (app_id, event_type, actor_id) VALUES (?, ?::lifecycle_event_type, ?)",
            appId,
            type,
            adminId,
        )
    }
}
