package kr.co.gscode.management.service

import com.jayway.jsonpath.JsonPath
import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.management.OpsIntegrationTest
import kr.co.gscode.management.app.FakeDeploymentPlatform
import kr.co.gscode.management.metrics.FakePrometheus
import org.hamcrest.Matchers.contains
import org.hamcrest.Matchers.empty
import org.hamcrest.Matchers.nullValue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 운영 현황 요약(OPS-09)·앱 목록(OPS-01)·앱 상세(OPS-10)를 실제 PostgreSQL과 플랫폼 JWT로 검증합니다(기능 명세서 9.1.1~9.1.3).
 * 비활성 판정은 실제 오늘(KST)로 하므로 마지막 접속은 오늘 기준 상대 날짜로 넣습니다.
 */
class ServiceApiTests : OpsIntegrationTest() {
    @Autowired
    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    private val today = LocalDate.now(ZoneId.of("Asia/Seoul"))
    private var adminId = 0L
    private var reviewerId = 0L
    private var ownerId = 0L
    private var otherOwnerId = 0L
    private var templateId = 0L

    @BeforeEach
    fun setUp() {
        jdbcTemplate.execute(
            "TRUNCATE app_health, lifecycle_event, publish_request_access_member, publish_request_access_department, " +
                "publish_request_data_source, publish_request, app_data_source, data_source, " +
                "notification, app, template, member RESTART IDENTITY CASCADE",
        )
        adminId = insertMember("ADMIN", "관리자")
        reviewerId = insertMember("REVIEWER", "승인자")
        ownerId = insertMember("DEVELOPER", "담당자")
        otherOwnerId = insertMember("DEVELOPER", "다른담당자")
        templateId =
            insertReturningId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
        FakeDeploymentPlatform.reset()
        FakePrometheus.reset()
    }

    @Nested
    inner class Summary {
        @Test
        fun `카드 숫자를 상태·비활성·심사 중·헬스로 센다`() {
            healthyApp("healthy")
            insertHealth(insertApp("down"), "PROD", "UNHEALTHY")
            insertHealth(insertApp("unknown"), "PROD", "UNKNOWN")
            insertPublishRequest(healthyApp("reviewing"))
            insertHealth(insertApp("idle", lastAccessedDaysAgo = 40), "PROD", "UNHEALTHY")
            insertApp("stopped", status = "STOPPED")
            insertApp("archived", status = "ARCHIVED")
            insertApp("disposed", status = "DISPOSED")

            get("/api/v1/admin/services/summary", adminId).andExpect {
                status { isOk() }
                jsonPath("$.data.total") { value(7) }
                jsonPath("$.data.running.count") { value(4) }
                jsonPath("$.data.running.reviewing") { value(1) }
                jsonPath("$.data.unhealthy.count") { value(2) }
                jsonPath("$.data.unhealthy.unknown") { value(1) }
                jsonPath("$.data.inactive") { value(1) }
                jsonPath("$.data.stopped.count") { value(2) }
                jsonPath("$.data.stopped.archived") { value(1) }
                jsonPath("$.data.lifecycleHalted.halted") { value(true) }
                jsonPath("$.data.lifecycleHalted.gapDates.length()") { value(30) }
            }
        }

        @Test
        fun `가동 카드 숫자와 같은 조건의 목록 건수가 같다`() {
            healthyApp("a")
            healthyApp("b")
            insertApp("idle", lastAccessedDaysAgo = 40)
            insertApp("stopped", status = "STOPPED")

            get("/api/v1/admin/services/summary", adminId).andExpect { jsonPath("$.data.running.count") { value(2) } }
            get("/api/v1/admin/services?status=DEVELOPING,OPERATING&inactive=false", adminId).andExpect {
                jsonPath("$.totalCount") { value(2) }
            }
        }

        @Test
        fun `중단 카드 숫자와 중단 상태 목록 건수가 같다(이전 보관 앱 포함)`() {
            healthyApp("a")
            insertApp("stopped", status = "STOPPED")
            insertApp("archived", status = "ARCHIVED")

            get("/api/v1/admin/services/summary", adminId).andExpect { jsonPath("$.data.stopped.count") { value(2) } }
            get("/api/v1/admin/services?status=STOPPED", adminId).andExpect { jsonPath("$.totalCount") { value(2) } }
        }

        @Test
        fun `현업자는 403이다`() {
            get("/api/v1/admin/services/summary", ownerId).andExpect { status { isForbidden() } }
        }
    }

    @Nested
    inner class List {
        @Test
        fun `페이지 번호가 아주 커도 offset이 넘치지 않고 빈 목록을 준다`() {
            insertApp("sales")

            get("/api/v1/admin/services?page=30000000&size=100", adminId).andExpect {
                status { isOk() }
                jsonPath("$.data") { value(empty<Any>()) }
                jsonPath("$.totalCount") { value(1) }
            }
        }

        @Test
        fun `기본은 폐기를 빼고 마지막 접속이 오래된 순이며 접속 기록이 없으면 맨 앞이다`() {
            val recent = insertApp("recent", lastAccessedDaysAgo = 1)
            val older = insertApp("older", lastAccessedDaysAgo = 5)
            val never = insertApp("never", lastAccessedDaysAgo = null)
            insertApp("disposed", status = "DISPOSED")

            get("/api/v1/admin/services", adminId).andExpect {
                jsonPath("$.totalCount") { value(3) }
                jsonPath("$.data[*].projectId") { value(contains(never.toInt(), older.toInt(), recent.toInt())) }
            }
        }

        @Test
        fun `행에 비활성 정보와 환경별 헬스, 담당자를 담는다`() {
            val appId = insertApp("idle", lastAccessedDaysAgo = 40, dev = true)
            insertHealth(appId, "PROD", "UNHEALTHY")

            get("/api/v1/admin/services", adminId).andExpect {
                jsonPath("$.data[0].appHealth") { value("UNHEALTHY") }
                jsonPath("$.data[0].inactive.detectedOn") { isNotEmpty() }
                jsonPath("$.data[0].inactive.notifiedOn") { value(nullValue()) }
                jsonPath("$.data[0].environments[0].env") { value("PROD") }
                jsonPath("$.data[0].environments[0].health") { value("UNHEALTHY") }
                jsonPath("$.data[0].environments[0].cpuPercent") { value(nullValue()) }
                jsonPath("$.data[0].environments[1].env") { value("DEV") }
                jsonPath("$.data[0].environments[1].health") { value("STARTING") }
                jsonPath("$.data[0].owner.name") { value("담당자") }
                jsonPath("$.data[0].currentOperation") { value(nullValue()) }
            }
        }

        @Test
        fun `헬스·타입·키워드·담당자·심사 중·비활성으로 거른다`() {
            val down = insertApp("down-api")
            insertHealth(down, "PROD", "UNHEALTHY")
            val static = insertApp("site", type = "STATIC_WEBSITE")
            val others = insertApp("others", owner = otherOwnerId)
            val reviewing = healthyApp("review")
            insertPublishRequest(reviewing)
            val idle = insertApp("idle", lastAccessedDaysAgo = 40)

            get("/api/v1/admin/services?health=UNHEALTHY", adminId).ids(down)
            get("/api/v1/admin/services?type=STATIC_WEBSITE", adminId).ids(static)
            get("/api/v1/admin/services?keyword=DOWN", adminId).ids(down)
            get("/api/v1/admin/services?ownerId=$otherOwnerId", adminId).ids(others)
            get("/api/v1/admin/services?reviewing=true", adminId).ids(reviewing)
            get("/api/v1/admin/services?inactive=true", adminId).ids(idle)
        }

        @Test
        fun `앱 DB를 쓰는 FE_BE 앱은 FE_BE_DB 필터로 거르고 usesAppDatabase로 알린다`() {
            val plain = insertApp("plain", type = "FE_BE")
            val withDb = insertApp("with-db", type = "FE_BE")
            useAppDatabase(withDb)
            val legacy = insertApp("legacy", type = "FE_BE_DB")
            val static = insertApp("site", type = "STATIC_WEBSITE")
            useAppDatabase(static)

            get("/api/v1/admin/services?type=FE_BE&sort=name", adminId).ids(plain)
            get("/api/v1/admin/services?type=FE_BE_DB&sort=name", adminId).ids(legacy, withDb)
            get("/api/v1/admin/services?type=FE_BE,STATIC_WEBSITE&sort=name", adminId).ids(plain, static)
            get("/api/v1/admin/services?keyword=with-db", adminId).andExpect {
                jsonPath("$.data[0].type") { value("FE_BE") }
                jsonPath("$.data[0].usesAppDatabase") { value(true) }
            }
            get("/api/v1/admin/services?keyword=plain", adminId).andExpect {
                jsonPath("$.data[0].usesAppDatabase") { value(false) }
            }
        }

        @Test
        fun `키워드는 앱 이름과 담당자 이름·사번에서 찾는다`() {
            val mine = insertApp("mine")
            val others = insertApp("others", owner = otherOwnerId)
            jdbcTemplate.update("UPDATE member SET employee_no='TEST-777' WHERE member_id=?", otherOwnerId)

            get("/api/v1/admin/services?keyword=MINE", adminId).ids(mine)
            get("/api/v1/admin/services?keyword=다른", adminId).ids(others)
            get("/api/v1/admin/services?keyword=test-777", adminId).ids(others)
        }

        @Test
        fun `이름순 정렬과 페이지를 지원한다`() {
            insertApp("b-app")
            val first = insertApp("a-app")

            get("/api/v1/admin/services?sort=name&page=1&size=1", adminId)
                .andExpect { jsonPath("$.totalCount") { value(2) } }
                .ids(first)
        }

        @Test
        fun `모르는 정렬 값은 400이고 없는 부서로 거르면 빈 목록이다`() {
            insertApp("app")

            get("/api/v1/admin/services?sort=cpu", adminId).andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("ERR-COMMON-01") }
            }
            get("/api/v1/admin/services?department=영업팀", adminId).andExpect {
                jsonPath("$.data") { value(empty<Any>()) }
                jsonPath("$.totalCount") { value(0) }
            }
        }

        @Test
        fun `저장된 담당자 부서로 목록을 거르고 사번과 부서를 반환한다`() {
            val appId = insertApp("profile-app")
            jdbcTemplate.update(
                "UPDATE member SET employee_no='TEST-001', department='Synthetic Department' WHERE member_id=(SELECT owner_id FROM app WHERE app_id=?)",
                appId,
            )
            mockMvc
                .get("/api/v1/admin/services") {
                    header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(adminId, setOf(PlatformRole.ADMIN)))
                    param("department", "Synthetic Department")
                }.andExpect {
                    status { isOk() }
                    jsonPath("$.totalCount") { value(1) }
                    jsonPath("$.data[0].owner.employeeNo") { value("TEST-001") }
                    jsonPath("$.data[0].owner.department") { value("Synthetic Department") }
                }
        }

        @Test
        fun `가동 중인 백엔드 앱의 CPU·메모리를 pod 하나 상한 대비 백분율로 채우고, 질의는 앱 수와 상관없이 두 번이다`() {
            val api = insertApp("api", dev = true)
            val other = insertApp("other")
            insertApp("site", type = "STATIC_WEBSITE")
            val stopped = insertApp("stopped", status = "STOPPED")
            // 묻지 않은 중지된 앱의 상한이 섞여 와도 쓰지 않아야 합니다.
            FakeDeploymentPlatform.respond = {
                200 to
                    FakeDeploymentPlatform.deployInfo(
                        FakeDeploymentPlatform.project(api, limits = 500 to 512),
                        FakeDeploymentPlatform.project(stopped, limits = 500 to 512),
                    )
            }
            FakePrometheus.respondInstant = { params ->
                val samples =
                    if ("process_cpu_usage" in params.getValue("query")) {
                        listOf(
                            mapOf("app_id" to "$api", "env" to "PROD") to "0.45",
                            mapOf("app_id" to "$api", "env" to "DEV") to "0.05",
                            mapOf("app_id" to "$stopped", "env" to "PROD") to "0.30",
                        )
                    } else {
                        listOf(mapOf("app_id" to "$api", "env" to "PROD") to "${256L * 1024 * 1024}")
                    }
                200 to FakePrometheus.vector(samples)
            }

            // 이름순: api, other, site, stopped
            get("/api/v1/admin/services?sort=name", adminId).andExpect {
                status { isOk() }
                // 450m ÷ 500m, 256MiB ÷ 512MiB
                jsonPath("$.data[0].environments[0].env") { value("PROD") }
                jsonPath("$.data[0].environments[0].cpuPercent") { value(90) }
                jsonPath("$.data[0].environments[0].memoryPercent") { value(50) }
                // 지표가 없는 값만 null입니다.
                jsonPath("$.data[0].environments[1].cpuPercent") { value(10) }
                jsonPath("$.data[0].environments[1].memoryPercent") { value(nullValue()) }
                // 상한을 모르는 앱, 정적 앱, 중지된 앱은 null입니다.
                jsonPath("$.data[1].environments[0].cpuPercent") { value(nullValue()) }
                jsonPath("$.data[2].environments[0].cpuPercent") { value(nullValue()) }
                jsonPath("$.data[3].environments[0].cpuPercent") { value(nullValue()) }
            }

            // 배포 플랫폼에는 가동 중인 백엔드 앱만 한 번에 묻고, Prometheus는 CPU·메모리 두 번만 부릅니다.
            assertEquals("$api,$other", FakeDeploymentPlatform.requests.single().projectIds)
            assertEquals(2, FakePrometheus.instantRequests.size)
            FakePrometheus.instantRequests.forEach { params ->
                assertTrue("app_id=~\"$api\"" in params.getValue("query"), params.getValue("query"))
                assertTrue("[5m]" in params.getValue("query"), params.getValue("query"))
            }
        }

        @Test
        fun `상한을 모르면 Prometheus를 부르지 않고, Prometheus가 실패해도 목록은 200이고 사용률만 null이다`() {
            val api = insertApp("api")

            get("/api/v1/admin/services", adminId).andExpect {
                jsonPath("$.data[0].environments[0].cpuPercent") { value(nullValue()) }
            }
            assertEquals(0, FakePrometheus.instantRequests.size)

            FakeDeploymentPlatform.respond = {
                200 to FakeDeploymentPlatform.deployInfo(FakeDeploymentPlatform.project(api, limits = 500 to 512))
            }
            FakePrometheus.respondInstant = { 500 to """{"status":"error","error":"boom"}""" }
            get("/api/v1/admin/services", adminId).andExpect {
                status { isOk() }
                jsonPath("$.data[0].environments[0].cpuPercent") { value(nullValue()) }
                jsonPath("$.data[0].environments[0].memoryPercent") { value(nullValue()) }
            }
            assertEquals(2, FakePrometheus.instantRequests.size)
        }
    }

    @Nested
    inner class Detail {
        @Test
        fun `상단 정보와 환경 패널, 정리 박스, 관리자 동작을 준다`() {
            val appId = insertApp("sales", dev = true)
            insertHealth(appId, "PROD", "HEALTHY")

            get("/api/v1/admin/services/$appId", adminId).andExpect {
                status { isOk() }
                jsonPath("$.data.name") { value("앱-sales") }
                jsonPath("$.data.domain") { value("sales") }
                jsonPath("$.data.template.name") { value("fullstack") }
                jsonPath("$.data.owner.retired") { value(false) }
                jsonPath("$.data.environments[0].env") { value("PROD") }
                jsonPath("$.data.environments[0].artifact") { value("sales:v1") }
                jsonPath("$.data.environments[0].health") { value("HEALTHY") }
                jsonPath("$.data.environments[0].url") { value("https://sales.gscode.co.kr") }
                jsonPath("$.data.environments[0].lastDeployedAt") { value(nullValue()) }
                jsonPath("$.data.environments[1].url") { value("https://sales.dev.gscode.co.kr") }
                jsonPath("$.data.lifecycle.stage") { value("ACTIVE") }
                jsonPath("$.data.currentOperation") { value(nullValue()) }
                jsonPath("$.data.allowedActions") { value(contains("STOP", "EXTEND", "CHANGE_OWNER")) }
            }
        }

        @Test
        fun `마지막 배포 시각을 배포 플랫폼에서 받아 환경별로 넣는다`() {
            val appId = insertApp("sales", dev = true)
            FakeDeploymentPlatform.respond = {
                200 to
                    FakeDeploymentPlatform.deployInfo(FakeDeploymentPlatform.project(appId, mapOf("PROD" to "2026-10-27T10:00:00+09:00")))
            }

            val body =
                get("/api/v1/admin/services/$appId", adminId)
                    .andExpect {
                        status { isOk() }
                        jsonPath("$.data.environments[0].env") { value("PROD") }
                        // 배포 플랫폼이 모르는 환경은 null입니다.
                        jsonPath("$.data.environments[1].env") { value("DEV") }
                        jsonPath("$.data.environments[1].lastDeployedAt") { value(nullValue()) }
                    }.andReturn()
                    .response.contentAsString

            assertEquals(
                OffsetDateTime.parse("2026-10-27T10:00:00+09:00").toInstant(),
                OffsetDateTime.parse(JsonPath.read<String>(body, "$.data.environments[0].lastDeployedAt")).toInstant(),
            )
            val request = FakeDeploymentPlatform.requests.single()
            assertEquals("$appId", request.projectIds)
            assertEquals("Bearer ${FakeDeploymentPlatform.TOKEN}", request.authorization)
        }

        @Test
        fun `배포 플랫폼이 실패해도 상세는 200이고 마지막 배포 시각만 null이다`() {
            val appId = insertApp("sales")
            FakeDeploymentPlatform.respond = { 500 to """{"error":{"code":"ERR-COMMON-99"}}""" }

            get("/api/v1/admin/services/$appId", adminId).andExpect {
                status { isOk() }
                jsonPath("$.data.environments[0].lastDeployedAt") { value(nullValue()) }
            }
            assertEquals(1, FakeDeploymentPlatform.requests.size)
        }

        @Test
        fun `DB 역할이 승인자면 관리자 토큰이어도 요약·목록·상세는 403이다`() {
            val appId = insertApp("sales")

            for (path in listOf("/api/v1/admin/services/summary", "/api/v1/admin/services", "/api/v1/admin/services/$appId")) {
                get(path, reviewerId).andExpect {
                    status { isForbidden() }
                    jsonPath("$.error.code") { value("ERR-COMMON-03") }
                }
            }
        }

        @Test
        fun `중지 작업 중이면 진행 중 작업과 시작한 사람을 주고 동작을 잠근다`() {
            val appId = insertApp("sales")
            jdbcTemplate.update(
                "INSERT INTO lifecycle_event (app_id, event_type, actor_id, detail) VALUES (?, 'STOP_STARTED', ?, '미사용')",
                appId,
                adminId,
            )

            get("/api/v1/admin/services/$appId", adminId).andExpect {
                jsonPath("$.data.currentOperation.operation") { value("STOP") }
                jsonPath("$.data.currentOperation.status") { value("IN_PROGRESS") }
                jsonPath("$.data.currentOperation.actor.name") { value("관리자") }
                jsonPath("$.data.environments[0].health") { value("NOT_APPLICABLE") }
                jsonPath("$.data.allowedActions") { value(empty<Any>()) }
            }
        }

        @Test
        fun `앱이 없으면 ERR-PROJ-01이다`() {
            get("/api/v1/admin/services/999", adminId).andExpect {
                status { isNotFound() }
                jsonPath("$.error.code") { value("ERR-PROJ-01") }
            }
        }
    }

    private fun get(
        path: String,
        memberId: Long,
    ) = mockMvc.get(path) { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId, setOf(PlatformRole.ADMIN))) }

    private fun ResultActionsDsl.ids(vararg appIds: Long) {
        andExpect { jsonPath("$.data[*].projectId") { value(contains(*appIds.map(Long::toInt).toTypedArray())) } }
    }

    /** 운영 중이고 PROD가 정상인 앱 */
    private fun healthyApp(domain: String): Long = insertApp(domain).also { insertHealth(it, "PROD", "HEALTHY") }

    private fun insertReturningId(
        sql: String,
        vararg args: Any?,
    ): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java, *args))

    private fun insertMember(
        role: String,
        name: String,
    ): Long =
        insertReturningId(
            "INSERT INTO member (name, sso_subject, email, role) VALUES (?, ?, ?, ?::member_role) RETURNING member_id",
            name,
            "sso-$name",
            "$name@example.com",
            role,
        )

    private fun insertApp(
        domain: String,
        status: String = "OPERATING",
        type: String = "FE_BE_DB",
        lastAccessedDaysAgo: Long? = 1,
        dev: Boolean = false,
        owner: Long = ownerId,
    ): Long =
        insertReturningId(
            "INSERT INTO app (name, type, category, owner_id, template_id, status, domain, develop_image_name, deploy_image_name, " +
                "last_accessed_at, created_at) VALUES (?, ?::app_type, 'DASHBOARD', ?, ?, ?::app_status, ?, ?, ?, ?, ?) RETURNING app_id",
            "앱-$domain",
            type,
            owner,
            templateId,
            status,
            domain,
            if (dev) "$domain:dev" else null,
            "$domain:v1",
            lastAccessedDaysAgo?.let { kst(today.minusDays(it)) },
            kst(today.minusDays(100)),
        )

    /** 앱 전용 DB 데이터 소스(공용 RDBMS의 `PRIVATE_APP_TABLE`, 테이블명 없음)를 붙입니다. */
    private fun useAppDatabase(appId: Long) {
        val dataSourceId =
            insertReturningId(
                "INSERT INTO data_source (target, permission, display_name) " +
                    "VALUES ('SHARED_RDBMS', ARRAY['PRIVATE_APP_TABLE']::data_source_permission[], '앱 전용 DB') RETURNING data_source_id",
            )
        jdbcTemplate.update("INSERT INTO app_data_source (app_id, data_source_id) VALUES (?, ?)", appId, dataSourceId)
    }

    private fun insertHealth(
        appId: Long,
        env: String,
        health: String,
    ) {
        jdbcTemplate.update(
            "INSERT INTO app_health (app_id, env, health, last_checked_at, last_healthy_at, changed_at) " +
                "VALUES (?, ?::app_env, ?::app_health_status, now(), now(), now())",
            appId,
            env,
            health,
        )
    }

    private fun insertPublishRequest(appId: Long) {
        jdbcTemplate.update(
            "INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status, created_at) " +
                "VALUES (?, ?, 'img', '변경', 'PENDING'::publish_request_status, now())",
            appId,
            ownerId,
        )
    }

    private fun kst(date: LocalDate): OffsetDateTime = date.atStartOfDay(ZoneId.of("Asia/Seoul")).toOffsetDateTime()
}
