package kr.co.gscode.management.health

import com.sun.net.httpserver.HttpServer
import kr.co.gscode.management.OpsIntegrationTest
import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.global.leader.LeaderElection
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.health.domain.AppHealthStatus
import kr.co.gscode.management.health.domain.HealthCheckTarget
import kr.co.gscode.management.health.repository.HealthCheckTargetRepository
import kr.co.gscode.management.health.service.ActuatorHealthProbe
import kr.co.gscode.management.health.service.AppHealthService
import kr.co.gscode.management.health.service.CommonOutageProperties
import kr.co.gscode.management.health.service.HealthCheckProperties
import kr.co.gscode.management.health.service.HealthCheckScheduler
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import java.net.InetSocketAddress
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * 헬스체크(기능 명세서 9.1.4)와 장애·복구 알림(9.1.5)을 실제 PostgreSQL과 로컬 HTTP 서버(가짜 앱 백엔드)로 검증합니다.
 * 주기 실행기는 테스트마다 직접 만들어 리더로 실행하고, 검사 주소는 로컬 서버의 `/{도메인}/actuator/health`로 바꿉니다.
 */
class HealthCheckIntegrationTests : OpsIntegrationTest() {
    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    lateinit var targetRepository: HealthCheckTargetRepository

    @Autowired
    lateinit var probe: ActuatorHealthProbe

    @Autowired
    lateinit var appHealthService: AppHealthService

    @Autowired
    lateinit var properties: HealthCheckProperties

    private lateinit var server: HttpServer

    /** 경로의 첫 부분(`{domain}` 또는 `{domain}-dev`)별로 정상 응답할지 */
    private val up = ConcurrentHashMap<String, Boolean>()
    private val clock = MutableClock(Instant.parse("2026-10-20T01:00:00Z"))
    private var adminId = 0L
    private var ownerId = 0L
    private var templateId = 0L

    @BeforeEach
    fun setUp() {
        jdbcTemplate.execute("TRUNCATE notification, app_health, lifecycle_event, app, template, member RESTART IDENTITY CASCADE")
        adminId = insertMember("ADMIN", "admin")
        ownerId = insertMember("DEVELOPER", "owner")
        templateId =
            insertReturningId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")

        server = HttpServer.create(InetSocketAddress("localhost", 0), 0)
        server.createContext("/") { exchange ->
            val ok = up[exchange.requestURI.path.split("/")[1]] == true
            val body = (if (ok) """{"status":"UP"}""" else """{"status":"DOWN"}""").toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(if (ok) 200 else 503, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
    }

    @AfterEach
    fun stopServer() = server.stop(0)

    @Nested
    inner class Targets {
        @Test
        fun `백엔드가 있는 가동 중인 앱의 배포가 있는 환경만 검사한다`() {
            val both = insertApp("both", AppStatus.OPERATING, dev = true, prod = true)
            val devOnly = insertApp("devonly", AppStatus.DEVELOPING, dev = true)
            insertApp("static", AppStatus.OPERATING, type = "STATIC_WEBSITE", dev = true, prod = true)
            insertApp("nodeploy", AppStatus.DEVELOPING)
            insertApp("stopped", AppStatus.STOPPED, dev = true, prod = true)

            assertEquals(
                listOf(
                    HealthCheckTarget(both, AppEnv.DEV, "both"),
                    HealthCheckTarget(both, AppEnv.PROD, "both"),
                    HealthCheckTarget(devOnly, AppEnv.DEV, "devonly"),
                ),
                targetRepository.findTargets(),
            )
        }

        @Test
        fun `중지·복구 작업 중이면 건너뛰고 재시작 작업 중이면 저장 상태와 상관없이 작업 중으로 검사한다`() {
            val stopping = insertApp("stopping", AppStatus.OPERATING, prod = true)
            insertEvent(stopping, "STOP_STARTED")
            val restarting = insertApp("restarting", AppStatus.STOPPED, prod = true)
            insertEvent(restarting, "RESTART_STARTED")
            insertEvent(insertApp("restoring", AppStatus.DISPOSED, prod = true), "RESTORE_STARTED")

            assertEquals(
                // 백업 복구는 데이터만 되살리고 중단 상태로 끝나 앱이 뜨지 않습니다.
                listOf(HealthCheckTarget(restarting, AppEnv.PROD, "restarting", operationInProgress = true)),
                targetRepository.findTargets(),
            )
        }

        @Test
        fun `기본 검사 주소는 서비스 주소의 actuator health다`() {
            assertEquals("https://sales.dev.gscode.co.kr/actuator/health", properties.urlOf(HealthCheckTarget(1, AppEnv.DEV, "sales")))
            assertEquals("https://sales.gscode.co.kr/actuator/health", properties.urlOf(HealthCheckTarget(1, AppEnv.PROD, "sales")))
        }
    }

    @Nested
    inner class Check {
        @Test
        fun `처음 검사한 환경이 정상이면 정상으로 남긴다`() {
            val appId = insertApp("sales", AppStatus.OPERATING, prod = true)
            up["sales"] = true
            clock.advance(Duration.between(clock.instant(), Instant.now().plusSeconds(1)))

            scheduler().checkAll()

            assertEquals(AppHealthStatus.HEALTHY, appHealthService.healthOf(appId, AppEnv.PROD))
        }

        @Test
        fun `PROD가 연속 3회 실패하면 장애가 되고 담당자와 관리자에게 한 번만 알린다`() {
            val appId = insertApp("sales", AppStatus.OPERATING, prod = true)

            healthyThenDown("sales", checksAfterDown = 4)

            assertEquals(AppHealthStatus.UNHEALTHY, appHealthService.healthOf(appId, AppEnv.PROD))
            assertEquals(listOf(ownerId to "[장애] 앱-sales (PROD)", adminId to "[장애] 앱-sales (PROD)"), notifications())
        }

        @Test
        fun `장애 알림은 담당자와 관리자 모두 열리지 않는 한국 시각만 짧게 받는다`() {
            insertApp("sales", AppStatus.OPERATING, prod = true)

            healthyThenDown("sales", checksAfterDown = 3)

            assertEquals(
                listOf("공개 주소가 2026-10-20 10:01부터 열리지 않습니다."),
                jdbcTemplate.queryForList("SELECT DISTINCT content FROM notification", String::class.java),
            )
        }

        @Test
        fun `DEV 장애는 담당자만 받는다`() {
            insertApp("sales", AppStatus.DEVELOPING, dev = true)

            healthyThenDown("sales-dev", checksAfterDown = 3)

            assertEquals(listOf(ownerId to "[장애] 앱-sales (DEV)"), notifications())
        }

        @Test
        fun `장애 뒤 연속 2회 성공하면 정상이 되고 복구를 알린다`() {
            val appId = insertApp("sales", AppStatus.OPERATING, prod = true)
            val scheduler = healthyThenDown("sales", checksAfterDown = 3)
            up["sales"] = true

            repeat(2) { next(scheduler) }

            assertEquals(AppHealthStatus.HEALTHY, appHealthService.healthOf(appId, AppEnv.PROD))
            assertEquals(2, notifications().count { it.second == "[복구] 앱-sales (PROD)" })
        }

        @Test
        fun `재시작 작업 중에는 기동 유예를 넘겨 장애가 되어도 알리지 않는다`() {
            val appId = insertApp("sales", AppStatus.STOPPED, prod = true)
            insertEvent(appId, "RESTART_STARTED")
            val scheduler = scheduler()

            // 첫 검사에서 기동 중으로 시작하고, 5분 뒤(11번째 검사)에 기동 유예를 넘긴다.
            repeat(11) { next(scheduler) }

            assertEquals(AppHealthStatus.UNHEALTHY, appHealthService.healthOf(appId, AppEnv.PROD))
            assertEquals(emptyList(), notifications())
        }

        @Test
        fun `다른 작업이 앱 행을 잡고 있으면 기다리지 않고 이번 결과를 버린 뒤 다음 주기에 남긴다`() {
            val appId = insertApp("sales", AppStatus.OPERATING, prod = true)
            up["sales"] = true
            clock.advance(Duration.between(clock.instant(), Instant.now().plusSeconds(1)))

            checkNotNull(jdbcTemplate.dataSource).connection.use { other ->
                other.autoCommit = false
                other.createStatement().use { it.execute("SELECT 1 FROM app WHERE app_id = $appId FOR UPDATE") }
                // 잠금을 기다리면 잠금을 풀 때까지 끝나지 않으므로 시간 안에 끝나지 않으면 실패한다.
                assertTimeoutPreemptively(Duration.ofSeconds(10)) { scheduler().checkAll() }
                assertNull(appHealthService.healthOf(appId, AppEnv.PROD))
                other.rollback()
            }

            scheduler().checkAll()

            assertEquals(AppHealthStatus.HEALTHY, appHealthService.healthOf(appId, AppEnv.PROD))
        }

        @Test
        fun `리더가 아니면 검사하지 않는다`() {
            val appId = insertApp("sales", AppStatus.OPERATING, prod = true)
            up["sales"] = true

            scheduler(leader = false).checkAll()

            assertNull(appHealthService.healthOf(appId, AppEnv.PROD))
        }
    }

    @Nested
    inner class CommonOutage {
        private val domains = listOf("sales", "stock", "price")

        /** 세 앱을 한 번 정상으로 검사한 뒤 모두 끊고 [checksAfterDown]번 더 검사한다. */
        private fun allHealthyThenDown(checksAfterDown: Int): HealthCheckScheduler {
            val scheduler = scheduler()
            domains.forEach { up[it] = true }
            scheduler.checkAll()
            domains.forEach { up[it] = false }
            repeat(checksAfterDown) { next(scheduler) }
            return scheduler
        }

        @Test
        fun `여러 앱이 함께 장애가 되면 앱별 알림 대신 관리자에게 공통 경로 장애를 한 번 알린다`() {
            val appIds = domains.map { insertApp(it, AppStatus.OPERATING, prod = true) }

            allHealthyThenDown(checksAfterDown = 6)

            appIds.forEach { assertEquals(AppHealthStatus.UNHEALTHY, appHealthService.healthOf(it, AppEnv.PROD)) }
            assertEquals(listOf(adminId to "[장애] 앱 공통 경로"), notifications())
            assertEquals(
                listOf("앱 3개 중 3개가 2026-10-20 10:00부터 함께 열리지 않습니다. 앱별 장애 알림은 이 알림으로 묶습니다."),
                jdbcTemplate.queryForList("SELECT content FROM notification", String::class.java),
            )
        }

        @Test
        fun `장애 판정 전에 함께 회복하면 알리지 않는다`() {
            domains.forEach { insertApp(it, AppStatus.OPERATING, prod = true) }
            val scheduler = allHealthyThenDown(checksAfterDown = 2)
            domains.forEach { up[it] = true }

            repeat(12) { next(scheduler) }

            assertEquals(emptyList(), notifications())
        }

        @Test
        fun `묶는 시간이 지나면 공통 경로 복구를 알리고 앱별 복구는 보내지 않는다`() {
            val appIds = domains.map { insertApp(it, AppStatus.OPERATING, prod = true) }
            val scheduler = allHealthyThenDown(checksAfterDown = 3)
            domains.forEach { up[it] = true }

            // 마지막으로 함께 실패한 뒤 5분이 되기 전(9회차)까지 묶고, 5분째 검사에서 끝낸다.
            repeat(9) { next(scheduler) }
            assertEquals(listOf(adminId to "[장애] 앱 공통 경로"), notifications())
            next(scheduler)

            appIds.forEach { assertEquals(AppHealthStatus.HEALTHY, appHealthService.healthOf(it, AppEnv.PROD)) }
            assertEquals(listOf(adminId to "[장애] 앱 공통 경로", adminId to "[복구] 앱 공통 경로"), notifications())
        }

        @Test
        fun `공통 경로 장애가 끝난 뒤에도 열리지 않는 앱은 앱별로 알린다`() {
            domains.forEach { insertApp(it, AppStatus.OPERATING, prod = true) }
            val scheduler = allHealthyThenDown(checksAfterDown = 3)
            up["sales"] = false
            up["stock"] = true
            up["price"] = true

            repeat(10) { next(scheduler) }

            assertEquals(
                listOf(
                    adminId to "[장애] 앱 공통 경로",
                    adminId to "[복구] 앱 공통 경로",
                    ownerId to "[장애] 앱-sales (PROD)",
                    adminId to "[장애] 앱-sales (PROD)",
                ),
                notifications(),
            )
        }
    }

    @Nested
    inner class MarkStarting {
        @Test
        fun `한 번도 검사하지 않은 환경도 기동 중으로 만든다`() {
            val appId = insertApp("sales", AppStatus.STOPPED, prod = true)

            appHealthService.markStarting(appId, AppEnv.PROD)

            assertEquals(AppHealthStatus.STARTING, appHealthService.healthOf(appId, AppEnv.PROD))
        }

        @Test
        fun `기동 중으로 바꾼 뒤 검사가 성공하면 정상이 된다`() {
            val appId = insertApp("sales", AppStatus.STOPPED, prod = true)
            insertEvent(appId, "RESTART_STARTED")
            appHealthService.markStarting(appId, AppEnv.PROD)
            up["sales"] = true
            clock.advance(Duration.between(clock.instant(), Instant.now().plusSeconds(1)))

            scheduler().checkAll()

            assertEquals(AppHealthStatus.HEALTHY, appHealthService.healthOf(appId, AppEnv.PROD))
        }
    }

    /** 한 번 정상으로 검사한 뒤 응답을 끊고, 30초 간격으로 [checksAfterDown]번 더 검사한다. */
    private fun healthyThenDown(
        key: String,
        checksAfterDown: Int,
    ): HealthCheckScheduler {
        val scheduler = scheduler()
        up[key] = true
        scheduler.checkAll()
        up[key] = false
        repeat(checksAfterDown) { next(scheduler) }
        return scheduler
    }

    private fun next(scheduler: HealthCheckScheduler) {
        clock.advance(Duration.ofSeconds(30))
        scheduler.checkAll()
    }

    private fun scheduler(leader: Boolean = true) =
        HealthCheckScheduler(
            LeaderElection { leader },
            targetRepository,
            probe,
            appHealthService,
            HealthCheckProperties(devUrl = url("{domain}-dev"), prodUrl = url("{domain}")),
            CommonOutageProperties(),
            clock,
        )

    private fun url(key: String) = "http://localhost:${server.address.port}/$key/actuator/health"

    /** 받은 사람과 제목. 알림 ID 순서 */
    private fun notifications(): List<Pair<Long, String>> =
        jdbcTemplate.query("SELECT recipient_id, title FROM notification ORDER BY notification_id") { rs, _ ->
            rs.getLong("recipient_id") to rs.getString("title")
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
            "INSERT INTO member (name, sso_subject, email, role) VALUES (?, ?, ?, ?::member_role) RETURNING member_id",
            name,
            "sso-$name",
            "$name@example.com",
            role,
        )

    private fun insertApp(
        domain: String,
        status: AppStatus,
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
            status.name,
            domain,
            if (dev) "$domain:dev" else null,
            if (prod) "$domain:v1" else null,
        )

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

    private class MutableClock(
        private var now: Instant,
    ) : Clock() {
        fun advance(duration: Duration) {
            now = now.plus(duration)
        }

        override fun instant(): Instant = now

        override fun getZone(): ZoneId = ZoneId.of("Asia/Seoul")

        override fun withZone(zone: ZoneId): Clock = this
    }
}
