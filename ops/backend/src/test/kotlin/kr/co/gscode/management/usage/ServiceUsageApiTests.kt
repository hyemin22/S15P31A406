package kr.co.gscode.management.usage

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.management.OpsIntegrationTest
import kr.co.gscode.management.app.repository.AppRepository
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.member.repository.MemberRepository
import kr.co.gscode.management.member.service.CurrentMemberService
import kr.co.gscode.management.usage.domain.UsageRange
import kr.co.gscode.management.usage.dto.ServiceUsageResponse
import kr.co.gscode.management.usage.repository.AppDailyAccessRepository
import kr.co.gscode.management.usage.service.ServiceUsageService
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import java.time.Clock
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * 활용도(OPS-05, 기능 명세서 9.2.2)를 실제 PostgreSQL의 접속 기록 테이블로 검증합니다.
 * 권한·오류·기간 길이는 API로, 날짜에 따라 달라지는 값은 오늘을 2026-10-26(KST)으로 고정한 서비스로 확인합니다.
 */
class ServiceUsageApiTests : OpsIntegrationTest() {
    @Autowired
    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    lateinit var memberRepository: MemberRepository

    @Autowired
    lateinit var appRepository: AppRepository

    @Autowired
    lateinit var appDailyAccessRepository: AppDailyAccessRepository

    private val today = LocalDate.parse("2026-10-26")
    private var adminId = 0L
    private var reviewerId = 0L
    private var ownerId = 0L
    private var userId = 0L
    private var templateId = 0L

    @BeforeEach
    fun setUp() {
        jdbcTemplate.execute(
            "TRUNCATE notification, app_health, lifecycle_event, app_daily_access, app, template, member RESTART IDENTITY CASCADE",
        )
        adminId = insertMember("ADMIN", "admin")
        reviewerId = insertMember("REVIEWER", "reviewer")
        ownerId = insertMember("DEVELOPER", "owner")
        userId = insertMember("DEVELOPER", "user")
        templateId =
            insertReturningId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
    }

    @Nested
    inner class Api {
        @Test
        fun `관리자와 승인자는 볼 수 있고 현업자는 담당자여도 403이다`() {
            val appId = insertApp("sales")

            mockMvc.get("/api/v1/services/$appId/usage") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }.andExpect {
                status { isOk() }
                jsonPath("$.data.range") { value("30d") }
                jsonPath("$.data.env") { value(null) }
                jsonPath("$.data.totalUsers") { value(0) }
                jsonPath("$.data.days.length()") { value(30) }
                jsonPath("$.data.days[29].userCount") { value(0) }
            }
            mockMvc
                .get("/api/v1/services/$appId/usage?range=7d&env=PROD") {
                    header(HttpHeaders.AUTHORIZATION, bearer(reviewerId, PlatformRole.REVIEWER))
                }.andExpect {
                    status { isOk() }
                    jsonPath("$.data.env") { value("PROD") }
                    jsonPath("$.data.days.length()") { value(7) }
                }
            mockMvc
                .get("/api/v1/services/$appId/usage") { header(HttpHeaders.AUTHORIZATION, bearer(ownerId, PlatformRole.DEVELOPER)) }
                .andExpect {
                    status { isForbidden() }
                    jsonPath("$.error.code") { value("ERR-COMMON-03") }
                }
        }

        @Test
        fun `범위가 허용값 밖이면 400, 앱이 없으면 404다`() {
            val appId = insertApp("sales")

            mockMvc.get("/api/v1/services/$appId/usage?range=1y") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("ERR-COMMON-01") }
                jsonPath("$.error.fields[0].field") { value("range") }
            }
            mockMvc.get("/api/v1/services/$appId/usage?env=QA") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }.andExpect {
                status { isBadRequest() }
            }
            mockMvc.get("/api/v1/services/99999/usage") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }.andExpect {
                status { isNotFound() }
                jsonPath("$.error.code") { value("ERR-PROJ-01") }
            }
        }
    }

    @Nested
    inner class Counts {
        @Test
        fun `오늘을 포함한 기간의 날짜별 사용자 수를 주고 접속이 없는 날은 0이다`() {
            val appId = insertApp("sales")
            insertAccess(appId, userId, "DEV", today)
            insertAccess(appId, userId, "PROD", today)
            insertAccess(appId, ownerId, "PROD", today)
            insertAccess(appId, userId, "DEV", today.minusDays(6))
            insertAccess(appId, ownerId, "DEV", today.minusDays(7))

            val usage = usage(appId, env = null, UsageRange.WEEK)

            assertEquals((6L downTo 0L).map { today.minusDays(it) }, usage.days.map { it.date })
            assertEquals(listOf(1L, 0L, 0L, 0L, 0L, 0L, 2L), usage.days.map { it.userCount })
            assertEquals(2, usage.totalUsers)
        }

        @Test
        fun `기간 사용자 수는 날짜별 사용자 수의 합이 아니라 서로 다른 사용자 수다`() {
            val appId = insertApp("sales")
            (0L..2L).forEach { insertAccess(appId, userId, "PROD", today.minusDays(it)) }

            val usage = usage(appId, env = null, UsageRange.WEEK)

            assertEquals(3, usage.days.sumOf { it.userCount })
            assertEquals(1, usage.totalUsers)
        }

        @Test
        fun `환경을 고르면 그 환경의 접속만 센다`() {
            val appId = insertApp("sales")
            insertAccess(appId, userId, "DEV", today)
            insertAccess(appId, ownerId, "PROD", today)
            insertAccess(appId, ownerId, "PROD", today.minusDays(1))

            val prod = usage(appId, AppEnv.PROD, UsageRange.WEEK)
            val dev = usage(appId, AppEnv.DEV, UsageRange.WEEK)

            assertEquals(AppEnv.PROD, prod.env)
            assertEquals(listOf(1L, 1L), prod.days.takeLast(2).map { it.userCount })
            assertEquals(1, prod.totalUsers)
            assertEquals(listOf(0L, 1L), dev.days.takeLast(2).map { it.userCount })
        }

        @Test
        fun `관리자와 승인자의 접속은 세지 않는다`() {
            val appId = insertApp("sales")
            insertAccess(appId, adminId, "PROD", today)
            insertAccess(appId, reviewerId, "PROD", today)
            insertAccess(appId, userId, "PROD", today)

            val usage = usage(appId, env = null, UsageRange.MONTH)

            assertEquals(30, usage.days.size)
            assertEquals(1, usage.days.last().userCount)
            assertEquals(1, usage.totalUsers)
        }
    }

    @Nested
    inner class LastAccess {
        @Test
        fun `마지막 접속은 기간과 상관없이 접속 기록에서 찾고 관리자 접속은 뺀다`() {
            val appId = insertApp("sales")
            val userAccess = kst(today.minusDays(40), 15)
            insertAccess(appId, userId, "PROD", today.minusDays(40), userAccess)
            insertAccess(appId, adminId, "PROD", today)

            val usage = usage(appId, env = null, UsageRange.WEEK)

            assertEquals(userAccess.toInstant(), usage.lastAccessedAt?.toInstant())
            assertEquals(0, usage.totalUsers)
        }

        @Test
        fun `접속 기록이 없으면 환경을 생략했을 때만 앱의 마지막 접속을 쓴다`() {
            val appLastAccess = kst(today.minusDays(150), 9)
            val appId = insertApp("sales", lastAccessedAt = appLastAccess)

            assertEquals(appLastAccess.toInstant(), usage(appId, env = null, UsageRange.WEEK).lastAccessedAt?.toInstant())
            assertNull(usage(appId, AppEnv.PROD, UsageRange.WEEK).lastAccessedAt)
        }
    }

    /** 오늘을 [today]로 고정한 서비스로 관리자가 조회합니다. */
    private fun usage(
        appId: Long,
        env: AppEnv?,
        range: UsageRange,
    ): ServiceUsageResponse =
        ServiceUsageService(
            CurrentMemberService({ adminId }, memberRepository),
            appRepository,
            appDailyAccessRepository,
            Clock.fixed(kst(today, 12).toInstant(), ZoneId.of("Asia/Seoul")),
        ).usage(appId, env, range)

    private fun kst(
        date: LocalDate,
        hour: Int,
    ): OffsetDateTime = date.atTime(hour, 0).atOffset(ZoneOffset.ofHours(9))

    private fun insertAccess(
        appId: Long,
        memberId: Long,
        env: String,
        date: LocalDate,
        at: OffsetDateTime = kst(date, 10),
    ) {
        jdbcTemplate.update(
            "INSERT INTO app_daily_access (app_id, env, member_id, access_date, last_accessed_at) VALUES (?, ?::app_env, ?, ?, ?)",
            appId,
            env,
            memberId,
            date,
            at,
        )
    }

    private fun bearer(
        memberId: Long,
        role: PlatformRole = PlatformRole.ADMIN,
    ) = TestPlatformJwts.bearer(memberId, setOf(role))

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
        lastAccessedAt: OffsetDateTime? = null,
    ): Long =
        insertReturningId(
            "INSERT INTO app (name, type, category, owner_id, template_id, status, domain, deploy_image_name, last_accessed_at) " +
                "VALUES (?, 'FE_BE_DB', 'DASHBOARD', ?, ?, 'OPERATING', ?, ?, ?) RETURNING app_id",
            "앱-$domain",
            ownerId,
            templateId,
            domain,
            "$domain:v1",
            lastAccessedAt,
        )
}
