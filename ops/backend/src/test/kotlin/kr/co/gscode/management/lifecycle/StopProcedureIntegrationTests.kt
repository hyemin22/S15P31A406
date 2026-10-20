package kr.co.gscode.management.lifecycle

import kr.co.gscode.management.OpsIntegrationTest
import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.lifecycle.backup.AppBackup
import kr.co.gscode.management.lifecycle.client.DeploymentRuntimeClient
import kr.co.gscode.management.lifecycle.client.ServingMode
import kr.co.gscode.management.lifecycle.domain.BackupTarget
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.domain.RunningOperation
import kr.co.gscode.management.lifecycle.repository.AppRuntimeRepository
import kr.co.gscode.management.lifecycle.repository.LifecycleStateRepository
import kr.co.gscode.management.lifecycle.service.LifecycleStateService
import kr.co.gscode.management.lifecycle.service.OperationExecutor
import kr.co.gscode.management.lifecycle.service.OperationResultRecorder
import kr.co.gscode.management.lifecycle.service.OperationStarter
import kr.co.gscode.management.lifecycle.service.ServingReconciler
import kr.co.gscode.management.lifecycle.service.StopProcedure
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 중지 절차(기능 명세서 9.3.6)와 서빙 정합화를 실제 PostgreSQL과 가짜 배포 플랫폼·백업으로 검증합니다.
 * 오늘은 2026-10-20(KST)로 고정하고, 실행기는 테스트마다 직접 만들어 동기로 실행합니다.
 */
class StopProcedureIntegrationTests : OpsIntegrationTest() {
    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    lateinit var operationStarter: OperationStarter

    @Autowired
    lateinit var lifecycleStateRepository: LifecycleStateRepository

    @Autowired
    lateinit var lifecycleStateService: LifecycleStateService

    @Autowired
    lateinit var appRuntimeRepository: AppRuntimeRepository

    @Autowired
    lateinit var operationResultRecorder: OperationResultRecorder

    private val clock = Clock.fixed(Instant.parse("2026-10-20T01:00:00Z"), ZoneId.of("Asia/Seoul"))

    /** 배포 플랫폼·백업 가짜가 받은 호출을 순서대로 남긴다. */
    private val calls = mutableListOf<String>()
    private val deployment = RecordingDeployment(calls)
    private val backup = RecordingBackup(calls)
    private var adminId = 0L
    private var ownerId = 0L
    private var templateId = 0L
    private var appSeq = 0

    @BeforeEach
    fun setUp() {
        jdbcTemplate.execute(
            "TRUNCATE lifecycle_event, publish_request_data_source, publish_request, app_data_source, data_source, app, template, member " +
                "RESTART IDENTITY CASCADE",
        )
        adminId = insertMember("ADMIN", "admin")
        ownerId = insertMember("DEVELOPER", "owner")
        templateId =
            insertReturningId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
    }

    @Nested
    inner class Succeed {
        @Test
        fun `서빙을 막고 백업한 뒤 실행을 멈추고 권한을 회수해 STOPPED가 된다`() {
            val appId = insertApp(type = "FE_BE", dev = true, prod = true)
            linkSharedTable(appId)

            stop(appId)

            assertEquals(
                listOf(
                    "precheck SHARED_DB_TABLES",
                    "serving DEV STOPPED_NOTICE",
                    "serving PROD STOPPED_NOTICE",
                    "backup SHARED_DB_TABLES",
                    "execution DEV false",
                    "execution PROD false",
                ),
                calls,
            )
            assertEquals(AppStatus.STOPPED, status(appId))
            assertFalse(hasGrantedAccess(appId))
            assertEquals("backup/$appId/1.dump", lastEvent(appId).backupKey)
            assertEquals("STOPPED" to adminId, lastEvent(appId).let { it.type to it.actorId })
        }

        @Test
        fun `승인 대기 중인 공개 요청이 있으면 사유를 붙여 반려를 요청한다`() {
            val appId = insertApp(prod = true)
            insertPendingReview(appId)

            stop(appId)

            assertEquals("reject 앱 중지로 자동 반려: 미사용 by $adminId", calls.first())
            assertEquals(AppStatus.STOPPED, status(appId))
        }

        @Test
        fun `백업 대상이 없는 정적 앱은 서빙만 전환하고 백업 키 없이 중지된다`() {
            val appId = insertApp(type = "STATIC_WEBSITE", prod = true)

            stop(appId)

            assertEquals(listOf("serving PROD STOPPED_NOTICE"), calls)
            assertEquals("STOPPED", lastEvent(appId).type)
            assertNull(lastEvent(appId).backupKey)
        }

        @Test
        fun `배포가 없는 앱은 서빙 전환과 실행 정지를 건너뛴다`() {
            val appId = insertApp(type = "FE_ONLY")

            stop(appId)

            assertEquals(emptyList<String>(), calls)
            assertEquals(AppStatus.STOPPED, status(appId))
        }

        @Test
        fun `자동 중지 대상이면 수행자 없이 중지된다`() {
            val appId = autoStopTarget()

            stop(appId, actorId = null)

            assertEquals("STOPPED" to null, lastEvent(appId).let { it.type to it.actorId })
        }
    }

    @Nested
    inner class Fail {
        @Test
        fun `반려 요청이 실패하면 아무것도 바꾸지 않고 실패로 닫는다`() {
            val appId = insertApp(prod = true)
            insertPendingReview(appId)
            deployment.failing += "reject"

            stop(appId)

            assertEquals(emptyList<String>(), calls)
            assertFailed(appId, "REJECT_REVIEW")
        }

        @Test
        fun `실패 설명에는 예외 메시지(내부 정보)를 넣지 않는다`() {
            val appId = insertApp(type = "FE_BE_DB", prod = true)
            backup.failing += "backup"

            stop(appId)

            assertEquals(
                "백업하지 못했습니다",
                jdbcTemplate.queryForObject(
                    "SELECT detail FROM lifecycle_event WHERE app_id = ? AND event_type = 'STOP_FAILED'",
                    String::class.java,
                    appId,
                ),
            )
        }

        @Test
        fun `사전 점검이 실패하면 서빙을 바꾸지 않고 실패로 닫는다`() {
            val appId = insertApp(type = "FE_BE_DB", prod = true)
            backup.failing += "precheck"

            stop(appId)

            assertEquals(emptyList<String>(), calls)
            assertFailed(appId, "PRECHECK")
        }

        @Test
        fun `일부 환경만 서빙이 바뀌고 실패하면 모두 되돌린다`() {
            val appId = insertApp(dev = true, prod = true)
            deployment.failing += "serving PROD STOPPED_NOTICE"

            stop(appId)

            assertEquals(listOf("serving DEV STOPPED_NOTICE", "serving DEV NORMAL", "serving PROD NORMAL"), calls)
            assertFailed(appId, "STOP_SERVING")
        }

        @Test
        fun `백업이 실패하면 서빙을 재개하고 실행은 멈추지 않는다`() {
            val appId = insertApp(type = "FE_BE_DB", prod = true)
            backup.failing += "backup"

            stop(appId)

            assertEquals(listOf("precheck POD_DB", "serving PROD STOPPED_NOTICE", "serving PROD NORMAL"), calls)
            assertFailed(appId, "BACKUP")
            assertTrue(hasGrantedAccess(appId))
        }

        @Test
        fun `자동 중지 중에 대상에서 빠지면 서빙을 재개하고 실패로 닫는다`() {
            val appId = insertApp(prod = true, lastAccessedAt = kst(10, 19))

            stop(appId, actorId = null)

            assertEquals(listOf("serving PROD STOPPED_NOTICE", "serving PROD NORMAL"), calls)
            assertFailed(appId, "CONFIRM_TARGET", actorId = null)
        }
    }

    @Nested
    inner class Retry {
        @Test
        fun `실행 정지가 실패하면 작업을 열어 둔 채 기다리고 새 리더가 백업을 다시 만들지 않고 마친다`() {
            val appId = insertApp(type = "FE_BE_DB", prod = true)
            deployment.failing += "execution PROD false"
            stop(appId)
            assertEquals(Operation.STOP, lifecycleStateRepository.findRunningOperation(appId)?.operation)
            assertEquals(AppStatus.OPERATING, status(appId))

            deployment.failing.clear()
            executor().poll()

            assertEquals(1, backup.created)
            assertEquals(AppStatus.STOPPED, status(appId))
            assertEquals("backup/$appId/1.dump", lastEvent(appId).backupKey)
        }
    }

    @Nested
    inner class ServingReconcile {
        @Test
        fun `리더가 되면 중지된 앱 중 서빙 중인 환경만 중지 안내 화면으로 되돌린다`() {
            val stopped = insertApp(status = AppStatus.STOPPED, dev = true, prod = true)
            val operating = insertApp(status = AppStatus.OPERATING, prod = true)
            deployment.serving[stopped] = mapOf(AppEnv.DEV to ServingMode.STOPPED_NOTICE, AppEnv.PROD to ServingMode.NORMAL)
            deployment.serving[operating] = mapOf(AppEnv.PROD to ServingMode.NORMAL)

            ServingReconciler({ true }, deployment, appRuntimeRepository).check()

            assertEquals(listOf("serving PROD STOPPED_NOTICE"), calls)
        }

        @Test
        fun `진행 중 작업이 있는 앱과 이미 리더였던 동안은 건드리지 않는다`() {
            val restarting = insertApp(status = AppStatus.STOPPED, prod = true)
            operationStarter.start(restarting, Operation.RESTART, adminId, null)
            deployment.serving[restarting] = mapOf(AppEnv.PROD to ServingMode.NORMAL)
            val reconciler = ServingReconciler({ true }, deployment, appRuntimeRepository)
            reconciler.check()
            val later = insertApp(status = AppStatus.STOPPED, prod = true)
            deployment.serving[later] = mapOf(AppEnv.PROD to ServingMode.NORMAL)

            reconciler.check()

            assertEquals(emptyList<String>(), calls)
        }
    }

    /** 배포 플랫폼 가짜. 호출을 "종류 대상 값" 문자열로 남기고, [failing]에 있는 호출은 실패시킨다. */
    private class RecordingDeployment(
        private val calls: MutableList<String>,
    ) : DeploymentRuntimeClient {
        val failing = mutableSetOf<String>()
        val serving = mutableMapOf<Long, Map<AppEnv, ServingMode>>()

        override fun rejectReview(
            projectId: Long,
            reason: String,
            actorId: Long?,
        ) = record("reject", "reject $reason by $actorId")

        override fun switchServing(
            projectId: Long,
            env: AppEnv,
            mode: ServingMode,
        ) = record("serving $env $mode")

        override fun setExecution(
            projectId: Long,
            env: AppEnv,
            running: Boolean,
        ) = record("execution $env $running")

        override fun servingOf(projectId: Long): Map<AppEnv, ServingMode> = serving[projectId].orEmpty()

        private fun record(
            call: String,
            recorded: String = call,
        ) {
            if (call in failing) error("$call 실패")
            calls += recorded
        }
    }

    /** 백업 가짜. 같은 작업(시작 기록)이면 처음 만든 키를 돌려주고, 새로 만든 횟수를 [created]로 센다. */
    private class RecordingBackup(
        private val calls: MutableList<String>,
    ) : AppBackup {
        val failing = mutableSetOf<String>()
        var created = 0
        private val keys = mutableMapOf<Long, String>()

        override fun precheck(
            appId: Long,
            target: BackupTarget,
        ) {
            if ("precheck" in failing) error("S3 쓰기 실패")
            calls += "precheck $target"
        }

        override fun backup(
            operation: RunningOperation,
            target: BackupTarget,
        ): String {
            if ("backup" in failing) error("덤프 실패")
            calls += "backup $target"
            return keys.getOrPut(operation.startedEventId) { "backup/${operation.appId}/${++created}.dump" }
        }

        override fun findBackup(operation: RunningOperation): String? = keys[operation.startedEventId]
    }

    private data class Event(
        val type: String,
        val actorId: Long?,
        val failedStep: String?,
        val backupKey: String?,
    )

    private fun executor() =
        OperationExecutor(
            { true },
            lifecycleStateRepository,
            operationResultRecorder,
            listOf(StopProcedure(deployment, backup, appRuntimeRepository, lifecycleStateService, clock)),
            { it.run() },
            clock,
        )

    /** [actorId]가 사유 "미사용"으로 중지를 시작하고 실행기를 한 번 돌린다. null이면 자동 중지. */
    private fun stop(
        appId: Long,
        actorId: Long? = adminId,
    ) {
        operationStarter.start(appId, Operation.STOP, actorId, "미사용")
        executor().poll()
    }

    private fun assertFailed(
        appId: Long,
        failedStep: String,
        actorId: Long? = adminId,
    ) {
        assertEquals(Event("STOP_FAILED", actorId, failedStep, null), lastEvent(appId))
        assertNull(lifecycleStateRepository.findRunningOperation(appId))
        assertEquals(AppStatus.OPERATING, status(appId))
    }

    /** 9/1 이후 접속이 없어 비활성이 되었고, 10/13 알림의 응답 기한(10/20)이 오늘이라 자동 중지 대상인 앱. */
    private fun autoStopTarget(): Long {
        val appId = insertApp(prod = true, lastAccessedAt = kst(9, 1))
        jdbcTemplate.update(
            "INSERT INTO lifecycle_event (app_id, event_type, respond_until, created_at) VALUES (?, 'OWNER_NOTIFIED', '2026-10-20', ?)",
            appId,
            kst(10, 13),
        )
        return appId
    }

    private fun status(appId: Long): AppStatus =
        AppStatus.valueOf(
            checkNotNull(jdbcTemplate.queryForObject("SELECT status::text FROM app WHERE app_id = ?", String::class.java, appId)),
        )

    /** 앱의 데이터 권한 중 부여된(`granted_at`이 있는) 것이 있는가. */
    private fun hasGrantedAccess(appId: Long): Boolean =
        jdbcTemplate.queryForObject(
            "SELECT bool_or(granted_at IS NOT NULL) FROM app_data_source WHERE app_id = ?",
            Boolean::class.java,
            appId,
        )
            ?: false

    private fun lastEvent(appId: Long): Event =
        jdbcTemplate.queryForObject(
            "SELECT event_type::text, actor_id, failed_step, backup_key FROM lifecycle_event WHERE app_id = ? ORDER BY lifecycle_event_id DESC LIMIT 1",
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

    /** 앱을 만들고, 데이터 권한 하나를 부여된 상태로 연결한다. */
    private fun insertApp(
        status: AppStatus = AppStatus.OPERATING,
        type: String = "FE_BE",
        dev: Boolean = false,
        prod: Boolean = false,
        lastAccessedAt: OffsetDateTime = kst(10, 19),
    ): Long {
        appSeq += 1
        val name = "app-$appSeq"
        val appId =
            insertReturningId(
                "INSERT INTO app (name, type, category, owner_id, template_id, status, domain, develop_image_name, deploy_image_name, " +
                    "last_accessed_at, created_at) VALUES (?, ?::app_type, 'DASHBOARD', ?, ?, ?::app_status, ?, ?, ?, ?, ?) RETURNING app_id",
                name,
                type,
                ownerId,
                templateId,
                status.name,
                name,
                if (dev) "img:dev" else null,
                if (prod) "img:prod" else null,
                lastAccessedAt,
                kst(8, 1),
            )
        linkDataSource(appId, "ATHENA_TABLE", "READ")
        return appId
    }

    /** 공용 DB의 앱 전용 테이블 권한을 연결한다. `FE_BE`의 백업 대상이 된다. */
    private fun linkSharedTable(appId: Long) = linkDataSource(appId, "SHARED_RDBMS", "PRIVATE_APP_TABLE")

    private fun linkDataSource(
        appId: Long,
        target: String,
        permission: String,
    ) {
        val dataSourceId =
            insertReturningId(
                "INSERT INTO data_source (target, permission, display_name) " +
                    "VALUES (?::data_source_target, ARRAY[?]::data_source_permission[], ?) RETURNING data_source_id",
                target,
                permission,
                "$target-$appId",
            )
        jdbcTemplate.update("INSERT INTO app_data_source (app_id, data_source_id, granted_at) VALUES (?, ?, now())", appId, dataSourceId)
    }

    private fun insertPendingReview(appId: Long) {
        jdbcTemplate.update(
            "INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status) VALUES (?, ?, 'img', '변경', 'PENDING')",
            appId,
            ownerId,
        )
    }

    /** 2026년 KST 오전 10시. */
    private fun kst(
        month: Int,
        day: Int,
    ): OffsetDateTime = OffsetDateTime.of(2026, month, day, 10, 0, 0, 0, ZoneOffset.ofHours(9))
}
