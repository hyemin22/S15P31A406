package kr.co.gscode.management.lifecycle

import jakarta.persistence.EntityManager
import kr.co.gscode.management.OpsIntegrationTest
import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.health.service.AppHealthService
import kr.co.gscode.management.lifecycle.client.DeploymentRuntimeClient
import kr.co.gscode.management.lifecycle.client.ServingMode
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.repository.AppRuntimeRepository
import kr.co.gscode.management.lifecycle.repository.LifecycleStateRepository
import kr.co.gscode.management.lifecycle.service.OperationExecutor
import kr.co.gscode.management.lifecycle.service.OperationResultRecorder
import kr.co.gscode.management.lifecycle.service.OperationStarter
import kr.co.gscode.management.lifecycle.service.RestoreProcedure
import kr.co.gscode.management.lifecycle.service.StartupCheck
import kr.co.gscode.management.notification.service.NotificationSender
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 보관 복구 절차(기능 명세서 9.3.12)를 실제 PostgreSQL과 가짜 배포 플랫폼으로 검증합니다.
 * 헬스체크 결과는 `app_health`에 직접 넣고, 시계는 시작 기록(DB 시각)과 같은 지금에서 시작해 테스트가 앞으로 돌립니다.
 * 실행기는 테스트마다 하나 만들어 재시도 대기를 기억하게 하고, 동기로 실행합니다.
 */
class RestoreProcedureIntegrationTests : OpsIntegrationTest() {
    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    lateinit var operationStarter: OperationStarter

    @Autowired
    lateinit var lifecycleStateRepository: LifecycleStateRepository

    @Autowired
    lateinit var appRuntimeRepository: AppRuntimeRepository

    @Autowired
    lateinit var appHealthService: AppHealthService

    @Autowired
    lateinit var operationResultRecorder: OperationResultRecorder

    @Autowired
    lateinit var notificationSender: NotificationSender

    @Autowired
    lateinit var entityManager: EntityManager

    private val clock = MutableClock(Instant.now())

    /** 배포 플랫폼 가짜가 받은 호출을 순서대로 남긴다. */
    private val calls = mutableListOf<String>()

    /** 이 문자열로 시작하는 호출은 실패시킨다(예: "redeploy PROD"). */
    private val failing = mutableSetOf<String>()
    private lateinit var executor: OperationExecutor
    private var adminId = 0L
    private var ownerId = 0L
    private var templateId = 0L
    private var appSeq = 0

    @BeforeEach
    fun setUp() {
        jdbcTemplate.execute(
            "TRUNCATE lifecycle_event, app_health, notification, publish_request_data_source, publish_request, app_data_source, " +
                "data_source, app, template, member RESTART IDENTITY CASCADE",
        )
        adminId = insertMember("ADMIN", "admin")
        ownerId = insertMember("DEVELOPER", "owner")
        templateId =
            insertReturningId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
        executor =
            OperationExecutor(
                { true },
                lifecycleStateRepository,
                operationResultRecorder,
                listOf(
                    RestoreProcedure(
                        RecordingDeployment(),
                        StartupCheck(appHealthService, clock),
                        appRuntimeRepository,
                        notificationSender,
                        entityManager,
                        clock,
                    ),
                ),
                { it.run() },
                clock,
            )
    }

    @Nested
    inner class Succeed {
        @Test
        fun `재배포하고 기준 환경이 정상이 되면 서빙을 재개하고 권한을 다시 부여해 OPERATING이 된다`() {
            val appId = insertApp(dev = true, prod = true)

            restore(appId)
            assertEquals(listOf("redeploy DEV", "redeploy PROD"), calls)
            assertEquals(AppStatus.ARCHIVED, status(appId))

            // 기준이 아닌 DEV가 장애여도 기준 환경(PROD)이 정상이면 성공이다.
            setHealth(appId, AppEnv.DEV, "UNHEALTHY")
            setHealth(appId, AppEnv.PROD, "HEALTHY")
            pollAfter(Duration.ofSeconds(20))

            assertEquals(listOf("redeploy DEV", "redeploy PROD", "serving DEV NORMAL", "serving PROD NORMAL"), calls)
            assertEquals(AppStatus.OPERATING, status(appId))
            assertTrue(hasGrantedAccess(appId))
            assertEquals(LocalDate.now(clock).plusDays(30), expiresOn(appId))
            assertEquals(Event("RESTORED", adminId), lastEvent(appId))
        }

        @Test
        fun `운영 배포가 없으면 DEV로 기동을 확인하고 DEVELOPING이 된다`() {
            val appId = insertApp(dev = true)

            restore(appId)
            setHealth(appId, AppEnv.DEV, "HEALTHY")
            pollAfter(Duration.ofSeconds(20))

            assertEquals(AppStatus.DEVELOPING, status(appId))
        }

        @Test
        fun `정적 앱은 아티팩트를 다시 배포하고 기동 확인 없이 서빙을 재개한다`() {
            val appId = insertApp(type = "STATIC_WEBSITE", prod = true)

            restore(appId)

            assertEquals(listOf("redeploy PROD", "serving PROD NORMAL"), calls)
            assertEquals(AppStatus.OPERATING, status(appId))
        }

        @Test
        fun `헬스체크하지 않는 FE_ONLY는 재배포하고 기동 확인 없이 서빙을 재개한다`() {
            val appId = insertApp(type = "FE_ONLY", prod = true)

            restore(appId)

            assertEquals(listOf("redeploy PROD", "serving PROD NORMAL"), calls)
            assertEquals(AppStatus.OPERATING, status(appId))
            assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM app_health", Int::class.java))
        }

        @Test
        fun `배포가 없는 앱은 런타임 제어 없이 DEVELOPING이 되고, 공개 승인 전이라 권한을 부여하지 않는다`() {
            val appId = insertApp(approved = false)

            restore(appId)

            assertEquals(emptyList<String>(), calls)
            assertEquals(AppStatus.DEVELOPING, status(appId))
            assertFalse(hasGrantedAccess(appId))
        }
    }

    /** 실패하면 어느 단계든 중지 안내 화면·자원 제거·권한 회수로 되돌려 ARCHIVED를 유지한다. 실패 설명은 단계별 고정 문구다. */
    @Nested
    inner class Fail {
        @Test
        fun `일부 환경만 재배포되고 실패하면 모두 되돌린다`() {
            val appId = insertApp(dev = true, prod = true)
            failing += "redeploy PROD"

            restore(appId)

            assertEquals(
                listOf("redeploy DEV", "serving DEV STOPPED_NOTICE", "serving PROD STOPPED_NOTICE", "delete DEV", "delete PROD"),
                calls,
            )
            assertFailed(appId, "REDEPLOY", "배포 플랫폼에 재배포를 요청하지 못했습니다")
        }

        @Test
        fun `기준 환경이 장애가 되면 만든 자원을 지우고 서빙은 재개하지 않는다`() {
            val appId = insertApp(prod = true)

            restore(appId)
            setHealth(appId, AppEnv.PROD, "UNHEALTHY")
            pollAfter(Duration.ofSeconds(20))

            assertEquals(listOf("redeploy PROD", "serving PROD STOPPED_NOTICE", "delete PROD"), calls)
            assertFailed(appId, "STARTUP_TIMEOUT", "기동 유예 5분 안에 PROD 환경이 정상이 되지 않았습니다")
        }

        @Test
        fun `서빙 재개가 실패하면 모든 환경을 중지 안내 화면으로 되돌리고 자원을 지운다`() {
            val appId = insertApp(dev = true, prod = true)
            failing += "serving PROD NORMAL"

            restore(appId)
            setHealth(appId, AppEnv.PROD, "HEALTHY")
            pollAfter(Duration.ofSeconds(20))

            assertEquals(
                listOf(
                    "redeploy DEV",
                    "redeploy PROD",
                    "serving DEV NORMAL",
                    "serving DEV STOPPED_NOTICE",
                    "serving PROD STOPPED_NOTICE",
                    "delete DEV",
                    "delete PROD",
                ),
                calls,
            )
            assertFailed(appId, "RESUME_SERVING", "배포 플랫폼에 서빙 재개를 요청하지 못했습니다")
            assertFalse(hasGrantedAccess(appId))
        }

        @Test
        fun `서빙 재개·권한 재부여 뒤 처음 단계부터 다시 실행해 기한을 넘기면 서빙과 권한까지 되돌린다`() {
            val appId = insertApp(prod = true)
            // 서빙 재개와 권한 재부여까지 끝난 복구가 10분 전에 시작됐고, 리더가 바뀌어 처음 단계부터 다시 실행한다.
            jdbcTemplate.update(
                "INSERT INTO lifecycle_event (app_id, event_type, actor_id, created_at) VALUES (?, 'RESTORE_STARTED', ?, now() - interval '10 minutes')",
                appId,
                adminId,
            )
            jdbcTemplate.update("UPDATE app_data_source SET granted_at = now() WHERE app_id = ?", appId)

            executor.poll()

            assertEquals(listOf("redeploy PROD", "serving PROD STOPPED_NOTICE", "delete PROD"), calls)
            assertFailed(appId, "STARTUP_TIMEOUT", "기동 유예 5분 안에 PROD 환경이 정상이 되지 않았습니다")
            assertFalse(hasGrantedAccess(appId))
        }
    }

    /** 복구 결과 알림(9.3.12, 9.4.1). 성공은 담당자와 관리자, 실패는 작업 실패라 관리자만 받는다. */
    @Nested
    inner class Notify {
        @Test
        fun `복구가 끝나면 담당자와 관리자에게 복구한 관리자와 사용 기한을 알린다`() {
            val appId = insertApp(type = "STATIC_WEBSITE", prod = true)

            restore(appId)

            assertEquals(listOf(adminId, ownerId), notices().map { it.recipientId }.sorted())
            assertTrue(notices().all { it.title == "[복구] app-1" })
            assertEquals(
                "관리자가 보관된 앱을 복구했습니다.\n복구한 관리자: admin\n사용 기한: ${LocalDate.now(clock).plusDays(30)}",
                notices().first().content,
            )
        }

        @Test
        fun `복구가 실패하면 관리자에게만 실패 단계와 원인을 알린다`() {
            val appId = insertApp(prod = true)
            failing += "redeploy PROD"

            restore(appId)

            assertEquals(
                listOf(
                    Notice(
                        adminId,
                        "[복구 실패] app-1",
                        "실패 단계: 재배포\n원인: 배포 플랫폼에 재배포를 요청하지 못했습니다\n앱은 보관 상태로 남아 있습니다.",
                    ),
                ),
                notices(),
            )
        }

        @Test
        fun `기동을 기다리는 동안에는 알리지 않는다`() {
            val appId = insertApp(prod = true)

            restore(appId)

            assertEquals(emptyList<Notice>(), notices())
        }
    }

    /** 배포 플랫폼 가짜. 호출을 "종류 환경 값" 문자열로 [calls]에 남긴다. 복구는 심사 취소·실행 정지·서빙 조회를 쓰지 않는다. */
    private inner class RecordingDeployment : DeploymentRuntimeClient {
        override fun cancelReview(
            projectId: Long,
            reason: String,
            actorId: Long?,
        ) = error("복구는 심사 취소를 요청하지 않습니다")

        override fun switchServing(
            projectId: Long,
            env: AppEnv,
            mode: ServingMode,
        ) = record("serving $env $mode")

        override fun setExecution(
            projectId: Long,
            env: AppEnv,
            running: Boolean,
        ) = error("복구는 실행 정지·재개를 요청하지 않습니다")

        override fun deleteResources(
            projectId: Long,
            env: AppEnv,
        ) = record("delete $env")

        override fun redeploy(
            projectId: Long,
            env: AppEnv,
        ) = record("redeploy $env")

        override fun deleteDataVolume(projectId: Long) = error("복구는 데이터 볼륨을 지우지 않습니다")

        override fun deleteConfig(projectId: Long) = error("복구는 앱 설정을 지우지 않습니다")

        override fun servingOf(projectId: Long): Map<AppEnv, ServingMode> = emptyMap()
    }

    /** 테스트가 앞으로 돌리는 시계. 실행기의 재시도 대기와 절차의 기동 기한이 이 시계를 쓴다. */
    private class MutableClock(
        var now: Instant,
    ) : Clock() {
        override fun getZone(): ZoneId = ZoneId.of("Asia/Seoul")

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = now
    }

    private fun record(call: String) {
        if (failing.any(call::startsWith)) error("$call 실패")
        calls += call
    }

    /** 관리자가 복구를 시작하고 실행기를 한 번 돌린다. */
    private fun restore(appId: Long) {
        operationStarter.start(appId, Operation.RESTORE, adminId, null)
        executor.poll()
    }

    /** 시계를 [elapsed]만큼 돌린 뒤 실행기를 한 번 돌린다. 재시도 대기(15초)가 지나야 기다리던 단계를 다시 실행한다. */
    private fun pollAfter(elapsed: Duration) {
        clock.now = clock.now.plus(elapsed)
        executor.poll()
    }

    private fun setHealth(
        appId: Long,
        env: AppEnv,
        health: String,
    ) {
        jdbcTemplate.update(
            "UPDATE app_health SET health = ?::app_health_status WHERE app_id = ? AND env = ?::app_env",
            health,
            appId,
            env.name,
        )
    }

    private data class Event(
        val type: String,
        val actorId: Long?,
        val failedStep: String? = null,
        val detail: String? = null,
    )

    private fun assertFailed(
        appId: Long,
        failedStep: String,
        detail: String,
    ) {
        assertEquals(Event("RESTORE_FAILED", adminId, failedStep, detail), lastEvent(appId))
        assertNull(lifecycleStateRepository.findRunningOperation(appId))
        assertEquals(AppStatus.ARCHIVED, status(appId))
    }

    private data class Notice(
        val recipientId: Long,
        val title: String,
        val content: String,
    )

    private fun notices(): List<Notice> =
        jdbcTemplate.query(
            "SELECT recipient_id, title, content FROM notification ORDER BY notification_id",
            { rs, _ -> Notice(rs.getLong(1), rs.getString(2), rs.getString(3)) },
        )

    private fun status(appId: Long): AppStatus =
        AppStatus.valueOf(
            checkNotNull(jdbcTemplate.queryForObject("SELECT status::text FROM app WHERE app_id = ?", String::class.java, appId)),
        )

    private fun expiresOn(appId: Long): LocalDate? =
        jdbcTemplate.queryForObject(
            "SELECT (expires_at AT TIME ZONE 'Asia/Seoul')::date FROM app WHERE app_id = ?",
            LocalDate::class.java,
            appId,
        )

    /** 앱의 데이터 권한 중 부여된(`granted_at`이 있는) 것이 있는가. */
    private fun hasGrantedAccess(appId: Long): Boolean =
        jdbcTemplate.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM app_data_source WHERE app_id = ? AND granted_at IS NOT NULL)",
            Boolean::class.java,
            appId,
        ) == true

    private fun lastEvent(appId: Long): Event =
        jdbcTemplate.queryForObject(
            "SELECT event_type::text, actor_id, failed_step, detail FROM lifecycle_event " +
                "WHERE app_id = ? ORDER BY lifecycle_event_id DESC LIMIT 1",
            { rs, _ -> Event(rs.getString(1), rs.getLong(2).takeUnless { rs.wasNull() }, rs.getString(3), rs.getString(4)) },
            appId,
        )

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

    /**
     * 보관된 앱을 만들고, 중지 때 회수된(`granted_at`이 빈) 데이터 소스 하나를 연결한다.
     * [approved]면 그 데이터 소스로 승인된 공개 요청을 남긴다(복구 때 다시 부여할 권한).
     */
    private fun insertApp(
        type: String = "FE_BE",
        dev: Boolean = false,
        prod: Boolean = false,
        approved: Boolean = true,
    ): Long {
        appSeq += 1
        val name = "app-$appSeq"
        val appId =
            insertReturningId(
                "INSERT INTO app (name, type, category, owner_id, template_id, status, domain, develop_image_name, deploy_image_name) " +
                    "VALUES (?, ?::app_type, 'DASHBOARD', ?, ?, 'ARCHIVED', ?, ?, ?) RETURNING app_id",
                name,
                type,
                ownerId,
                templateId,
                name,
                if (dev) "img:dev" else null,
                if (prod) "img:prod" else null,
            )
        val dataSourceId =
            insertReturningId(
                "INSERT INTO data_source (target, permission, display_name) " +
                    "VALUES ('ATHENA_TABLE', ARRAY['READ']::data_source_permission[], ?) RETURNING data_source_id",
                "ATHENA_TABLE-$appId",
            )
        jdbcTemplate.update("INSERT INTO app_data_source (app_id, data_source_id, granted_at) VALUES (?, ?, NULL)", appId, dataSourceId)
        if (approved) {
            val requestId =
                insertReturningId(
                    "INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status) " +
                        "VALUES (?, ?, 'img', '변경', 'APPROVED') RETURNING publish_request_id",
                    appId,
                    ownerId,
                )
            jdbcTemplate.update(
                "INSERT INTO publish_request_data_source (publish_request_id, data_source_id) VALUES (?, ?)",
                requestId,
                dataSourceId,
            )
        }
        return appId
    }
}
