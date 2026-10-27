package kr.co.gscode.management.lifecycle

import jakarta.persistence.EntityManager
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
import kr.co.gscode.management.notification.service.NotificationSender
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.AbstractDataSource
import org.springframework.transaction.support.TransactionTemplate
import java.sql.Connection
import java.sql.SQLException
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

    @Autowired
    lateinit var notificationSender: NotificationSender

    @Autowired
    lateinit var entityManager: EntityManager

    @Autowired
    lateinit var transactionTemplate: TransactionTemplate

    private val clock = Clock.fixed(Instant.parse("2026-10-20T01:00:00Z"), ZoneId.of("Asia/Seoul"))

    /** 배포 플랫폼·백업 가짜가 받은 호출을 순서대로 남긴다. */
    private val calls = mutableListOf<String>()

    /** 이 문자열로 시작하는 호출은 실패시킨다(예: "backup", "serving PROD STOPPED_NOTICE"). */
    private val failing = mutableSetOf<String>()
    private val deployment = RecordingDeployment()
    private val backup = RecordingBackup()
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
            linkDataSource(appId, "SHARED_RDBMS", "PRIVATE_APP_TABLE") // FE_BE의 백업 대상(공용 DB 앱 전용 테이블)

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
            assertEquals(Event("STOPPED", adminId, backupKey = "backup/$appId/1.dump"), lastEvent(appId))
        }

        @Test
        fun `승인 대기 중인 공개 요청이 있으면 사유를 붙여 취소를 요청한다`() {
            val appId = insertApp(prod = true)
            insertPendingReview(appId)

            stop(appId)

            assertEquals("cancel 앱 중지로 자동 취소: 미사용 by $adminId", calls.first())
            assertEquals(AppStatus.STOPPED, status(appId))
        }

        @Test
        fun `백업 대상이 없는 정적 앱은 서빙만 전환하고 백업 키 없이 중지된다`() {
            val appId = insertApp(type = "STATIC_WEBSITE", prod = true)

            stop(appId)

            assertEquals(listOf("serving PROD STOPPED_NOTICE"), calls)
            assertEquals(Event("STOPPED", adminId), lastEvent(appId))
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

            assertEquals(Event("STOPPED", null), lastEvent(appId))
        }
    }

    /** 실패 설명은 단계별 고정 문구다. 가짜가 던지는 예외 메시지("… 실패")는 화면에 보이는 설명에 들어가지 않는다. */
    @Nested
    inner class Fail {
        @Test
        fun `심사 취소 요청이 실패하면 아무것도 바꾸지 않고 실패로 닫는다`() {
            val appId = insertApp(prod = true)
            insertPendingReview(appId)
            failing += "cancel"

            stop(appId)

            assertEquals(emptyList<String>(), calls)
            assertFailed(appId, "CANCEL_REVIEW", "배포 플랫폼에 심사 취소를 요청하지 못했습니다")
        }

        @Test
        fun `사전 점검이 실패하면 서빙을 바꾸지 않고 실패로 닫는다`() {
            val appId = insertApp(type = "FE_BE_DB", prod = true)
            failing += "precheck"

            stop(appId)

            assertEquals(emptyList<String>(), calls)
            assertFailed(appId, "PRECHECK", "백업 사전 점검(대상 접속, S3 쓰기)에 실패했습니다")
        }

        @Test
        fun `일부 환경만 서빙이 바뀌고 실패하면 모두 되돌린다`() {
            val appId = insertApp(dev = true, prod = true)
            failing += "serving PROD STOPPED_NOTICE"

            stop(appId)

            assertEquals(listOf("serving DEV STOPPED_NOTICE", "serving DEV NORMAL", "serving PROD NORMAL"), calls)
            assertFailed(appId, "STOP_SERVING", "배포 플랫폼에 서빙 전환을 요청하지 못했습니다")
        }

        @Test
        fun `백업이 실패하면 서빙을 재개하고 실행은 멈추지 않는다`() {
            val appId = insertApp(type = "FE_BE_DB", prod = true)
            failing += "backup"

            stop(appId)

            assertEquals(listOf("precheck POD_DB", "serving PROD STOPPED_NOTICE", "serving PROD NORMAL"), calls)
            assertFailed(appId, "BACKUP", "백업하지 못했습니다")
            assertTrue(hasGrantedAccess(appId))
        }

        @Test
        fun `자동 중지 중에 대상에서 빠지면 서빙을 재개하고 실패로 닫는다`() {
            val appId = insertApp(prod = true, lastAccessedAt = kst(10, 19))

            stop(appId, actorId = null)

            assertEquals(listOf("serving PROD STOPPED_NOTICE", "serving PROD NORMAL"), calls)
            assertFailed(appId, "CONFIRM_TARGET", "자동 중지 대상이 아닙니다(접속·연장·심사 등)", actorId = null)
        }
    }

    @Nested
    inner class Retry {
        @Test
        fun `실행 정지가 실패하면 작업을 열어 둔 채 기다리고 새 리더가 사전 점검·백업을 다시 하지 않고 마친다`() {
            val appId = insertApp(type = "FE_BE_DB", prod = true)
            failing += "execution PROD false"
            stop(appId)
            assertEquals(Operation.STOP, lifecycleStateRepository.findRunningOperation(appId)?.operation)
            assertEquals(AppStatus.OPERATING, status(appId))

            failing.clear()
            executor().poll()

            assertEquals(1, backup.created)
            assertEquals(1, calls.count { it.startsWith("precheck") })
            assertEquals(1, calls.count { it.startsWith("backup") })
            assertEquals(AppStatus.STOPPED, status(appId))
            assertEquals(Event("STOPPED", adminId, backupKey = "backup/$appId/1.dump"), lastEvent(appId))
        }
    }

    /** 중지 결과 알림(9.3.6 9단계, 9.3.7, 9.3.11). 알림은 결과 기록과 같은 트랜잭션에 남습니다. */
    @Nested
    inner class Notify {
        @Test
        fun `수동 중지가 끝나면 담당자에게만 관리자·사유·보관 예정일을 알린다`() {
            val appId = insertApp(prod = true)

            stop(appId)

            assertEquals(
                listOf(
                    Notice(
                        ownerId,
                        "[중지] app-1",
                        "관리자가 중지했습니다.\n중지한 관리자: admin\n사유: 미사용\n보관 예정일: 2026-11-19\n다시 쓰려면 관리자에게 재시작을 요청하세요.",
                    ),
                ),
                notices(),
            )
        }

        @Test
        fun `자동 중지가 끝나면 담당자와 관리자에게 무응답 중지를 알린다`() {
            autoStopTarget()

            stop(1, actorId = null)

            assertEquals(listOf(adminId, ownerId), notices().map { it.recipientId }.sorted())
            assertTrue(notices().all { it.title == "[중지] app-1" && it.content.contains("사유: 무응답") })
        }

        @Test
        fun `중지가 실패하면 관리자에게만 실패 단계와 원인을 알린다`() {
            val appId = insertApp(type = "FE_BE_DB", prod = true)
            failing += "backup"

            stop(appId)

            assertEquals(
                listOf(Notice(adminId, "[중지 실패] app-1", "실패 단계: 백업\n원인: 백업하지 못했습니다")),
                notices(),
            )
        }

        @Test
        fun `같은 알림에 대한 자동 중지가 세 번째 실패하면 수동 조치 필요로 알린다`() {
            val appId = autoStopTarget()
            repeat(2) {
                insertEvent(appId, "STOP_STARTED")
                insertEvent(appId, "STOP_FAILED")
            }
            failing += "serving PROD STOPPED_NOTICE"

            stop(appId, actorId = null)

            val notice = notices().single()
            assertEquals("[중지 실패] app-1 — 수동 조치 필요", notice.title)
            assertTrue(notice.content.contains("자동 재시도를 멈췄습니다"))
        }

        @Test
        fun `실행 정지를 재시도하는 동안에는 알리지 않는다`() {
            val appId = insertApp(prod = true)
            failing += "execution PROD false"

            stop(appId)

            assertEquals(emptyList<Notice>(), notices())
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

            reconciler().check()

            assertEquals(listOf("serving PROD STOPPED_NOTICE"), calls)
        }

        @Test
        fun `진행 중 작업이 있는 앱과 이미 리더였던 동안은 건드리지 않는다`() {
            val restarting = insertApp(status = AppStatus.STOPPED, prod = true)
            operationStarter.start(restarting, Operation.RESTART, adminId, null)
            deployment.serving[restarting] = mapOf(AppEnv.PROD to ServingMode.NORMAL)
            val reconciler = reconciler()
            reconciler.check()
            val later = insertApp(status = AppStatus.STOPPED, prod = true)
            deployment.serving[later] = mapOf(AppEnv.PROD to ServingMode.NORMAL)

            reconciler.check()

            assertEquals(emptyList<String>(), calls)
        }

        @Test
        fun `대상 목록을 읽은 뒤 재시작이 시작된 앱은 서빙을 되돌리지 않는다`() {
            val first = insertApp(status = AppStatus.STOPPED, prod = true)
            val restarting = insertApp(status = AppStatus.STOPPED, prod = true)
            deployment.serving[first] = mapOf(AppEnv.PROD to ServingMode.NORMAL)
            deployment.serving[restarting] = mapOf(AppEnv.PROD to ServingMode.NORMAL)
            // 첫 앱을 확인하는 사이 관리자가 두 번째 앱의 재시작을 시작했고, 재시작이 서빙을 재개했다.
            deployment.onServingOf[first] = { operationStarter.start(restarting, Operation.RESTART, adminId, null) }

            reconciler().check()

            assertEquals(listOf("serving PROD STOPPED_NOTICE"), calls)
            assertEquals(Operation.RESTART, lifecycleStateRepository.findRunningOperation(restarting)?.operation)
        }

        @Test
        fun `조회에 실패한 앱만 다음 확인 때 재시도하고 성공한 앱은 반복하지 않는다`() {
            val failed = insertApp(status = AppStatus.STOPPED, prod = true)
            val healthy = insertApp(status = AppStatus.ARCHIVED, prod = true)
            deployment.serving[failed] = mapOf(AppEnv.PROD to ServingMode.NORMAL)
            deployment.serving[healthy] = mapOf(AppEnv.PROD to ServingMode.NORMAL)
            deployment.onServingOf[failed] = { error("일시적인 런타임 조회 실패") }
            val reconciler = reconciler()

            reconciler.check()
            assertEquals(listOf(failed, healthy), deployment.servingQueries)
            assertEquals(listOf("serving PROD STOPPED_NOTICE"), calls)

            reconciler.check()
            reconciler.check()
            assertEquals(listOf(failed, healthy, failed), deployment.servingQueries)
            assertEquals(List(2) { "serving PROD STOPPED_NOTICE" }, calls)
        }

        @Test
        fun `일부 환경 전환 뒤 실패하면 재조회해 아직 서빙 중인 환경만 다시 전환한다`() {
            val appId = insertApp(status = AppStatus.STOPPED, dev = true, prod = true)
            deployment.serving[appId] = mapOf(AppEnv.DEV to ServingMode.NORMAL, AppEnv.PROD to ServingMode.NORMAL)
            failing += "serving PROD"
            val reconciler = reconciler()

            reconciler.check()
            assertEquals(listOf("serving DEV STOPPED_NOTICE"), calls)
            failing.clear()
            reconciler.check()
            reconciler.check()
            assertEquals(listOf("serving DEV STOPPED_NOTICE", "serving PROD STOPPED_NOTICE"), calls)
            assertEquals(listOf(appId, appId), deployment.servingQueries)
        }

        @Test
        fun `여러 주기 연속으로 실패해도 성공할 때까지 재시도한다`() {
            val appId = insertApp(status = AppStatus.ARCHIVED, prod = true)
            deployment.serving[appId] = mapOf(AppEnv.PROD to ServingMode.NORMAL)
            failing += "serving PROD"
            val reconciler = reconciler()

            reconciler.check()
            reconciler.check()
            assertEquals(emptyList<String>(), calls)
            failing.clear()
            reconciler.check()
            reconciler.check()
            assertEquals(listOf(appId, appId, appId), deployment.servingQueries)
            assertEquals(listOf("serving PROD STOPPED_NOTICE"), calls)
        }

        @Test
        fun `재시도 전에 가동 상태가 된 앱은 전환하지 않고 대기에서 제외한다`() {
            val appId = insertApp(status = AppStatus.STOPPED, prod = true)
            deployment.serving[appId] = mapOf(AppEnv.PROD to ServingMode.NORMAL)
            deployment.onServingOf[appId] = { error("일시적인 조회 실패") }
            val reconciler = reconciler()
            reconciler.check()

            transactionTemplate.executeWithoutResult { appRuntimeRepository.updateStatus(appId, AppStatus.OPERATING) }
            reconciler.check()
            reconciler.check()
            assertEquals(listOf(appId), deployment.servingQueries)
            assertEquals(emptyList<String>(), calls)
        }

        @Test
        fun `재시작이나 복구가 시작된 앱은 재시도에서 건드리지 않는다`() {
            val stopped = insertApp(status = AppStatus.STOPPED, prod = true)
            val archived = insertApp(status = AppStatus.ARCHIVED, prod = true)
            for (appId in listOf(stopped, archived)) {
                deployment.serving[appId] = mapOf(AppEnv.PROD to ServingMode.NORMAL)
                deployment.onServingOf[appId] = { error("일시적인 조회 실패") }
            }
            val reconciler = reconciler()
            reconciler.check()
            operationStarter.start(stopped, Operation.RESTART, adminId, null)
            operationStarter.start(archived, Operation.RESTORE, adminId, null)

            reconciler.check()
            reconciler.check()
            assertEquals(listOf(stopped, archived), deployment.servingQueries)
            assertEquals(emptyList<String>(), calls)
        }

        @Test
        fun `리더를 잃으면 재시도하지 않고 다시 리더가 될 때 현재 대상으로 바꾼다`() {
            var leader = true
            val previous = insertApp(status = AppStatus.STOPPED, prod = true)
            deployment.serving[previous] = mapOf(AppEnv.PROD to ServingMode.NORMAL)
            deployment.onServingOf[previous] = { error("일시적인 조회 실패") }
            val reconciler = ServingReconciler({ leader }, deployment, appRuntimeRepository, lifecycleStateRepository, transactionTemplate)
            reconciler.check()

            leader = false
            reconciler.check()
            assertEquals(listOf(previous), deployment.servingQueries)
            transactionTemplate.executeWithoutResult { appRuntimeRepository.updateStatus(previous, AppStatus.OPERATING) }
            val current = insertApp(status = AppStatus.STOPPED, prod = true)
            deployment.serving[current] = mapOf(AppEnv.PROD to ServingMode.NORMAL)
            leader = true
            reconciler.check()
            assertEquals(listOf(previous, current), deployment.servingQueries)
            assertEquals(listOf("serving PROD STOPPED_NOTICE"), calls)
        }

        @Test
        fun `대상 목록 조회 실패도 다음 확인에서 다시 시도한다`() {
            val appId = insertApp(status = AppStatus.STOPPED, prod = true)
            deployment.serving[appId] = mapOf(AppEnv.PROD to ServingMode.NORMAL)
            val original = requireNotNull(jdbcTemplate.dataSource)
            var fail = true
            val source =
                object : AbstractDataSource() {
                    override fun getConnection(): Connection {
                        if (fail) throw SQLException("일시적인 DB 연결 실패")
                        return original.connection
                    }

                    override fun getConnection(
                        username: String,
                        password: String,
                    ): Connection = getConnection()
                }
            val repository = AppRuntimeRepository(JdbcClient.create(source))
            val reconciler = ServingReconciler({ true }, deployment, repository, lifecycleStateRepository, transactionTemplate)
            reconciler.check()
            assertEquals(emptyList<Long>(), deployment.servingQueries)
            fail = false
            reconciler.check()
            reconciler.check()
            assertEquals(listOf(appId), deployment.servingQueries)
            assertEquals(listOf("serving PROD STOPPED_NOTICE"), calls)
        }

        @Test
        fun `재시도 전에 삭제된 앱은 호출 없이 대기에서 제외한다`() {
            val appId = insertApp(status = AppStatus.STOPPED, prod = true)
            deployment.onServingOf[appId] = { error("일시적인 조회 실패") }
            val reconciler = reconciler()
            reconciler.check()
            transactionTemplate.executeWithoutResult { appRuntimeRepository.updateStatus(appId, AppStatus.DISPOSED) }

            reconciler.check()
            reconciler.check()
            assertEquals(listOf(appId), deployment.servingQueries)
            assertEquals(emptyList<String>(), calls)
        }
    }

    /** 배포 플랫폼 가짜. 호출을 "종류 대상 값" 문자열로 [calls]에 남긴다. */
    private inner class RecordingDeployment : DeploymentRuntimeClient {
        val serving = mutableMapOf<Long, Map<AppEnv, ServingMode>>()
        val servingQueries = mutableListOf<Long>()

        /** 서빙 상태를 조회할 때 한 번 실행할 일(앱 ID별). 조회하는 사이에 일어난 일을 흉내 낸다. */
        val onServingOf = mutableMapOf<Long, () -> Unit>()

        override fun cancelReview(
            projectId: Long,
            reason: String,
            actorId: Long?,
        ) = record("cancel $reason by $actorId")

        override fun switchServing(
            projectId: Long,
            env: AppEnv,
            mode: ServingMode,
        ) {
            record("serving $env $mode")
            serving[projectId] = serving[projectId].orEmpty() + (env to mode)
        }

        override fun setExecution(
            projectId: Long,
            env: AppEnv,
            running: Boolean,
        ) = record("execution $env $running")

        override fun deleteResources(
            projectId: Long,
            env: AppEnv,
        ) = record("delete $env")

        override fun redeploy(
            projectId: Long,
            env: AppEnv,
        ) = record("redeploy $env")

        override fun deleteDataVolume(projectId: Long) = error("중지는 데이터 볼륨을 지우지 않습니다")

        override fun deleteConfig(projectId: Long) = error("중지는 앱 설정을 지우지 않습니다")

        override fun servingOf(projectId: Long): Map<AppEnv, ServingMode> {
            servingQueries += projectId
            onServingOf.remove(projectId)?.invoke()
            return serving[projectId].orEmpty()
        }
    }

    /** 백업 가짜. 같은 작업(시작 기록)이면 처음 만든 키를 돌려주고, 새로 만든 횟수를 [created]로 센다. */
    private inner class RecordingBackup : AppBackup {
        var created = 0
        private val keys = mutableMapOf<Long, String>()

        override fun precheck(
            appId: Long,
            target: BackupTarget,
        ) = record("precheck $target")

        override fun backup(
            operation: RunningOperation,
            target: BackupTarget,
        ): String {
            record("backup $target")
            return keys.getOrPut(operation.startedEventId) { "backup/${operation.appId}/${++created}.dump" }
        }

        override fun findBackup(operation: RunningOperation): String? = keys[operation.startedEventId]

        override fun tagDisposed(appId: Long) = error("중지는 백업에 폐기 태그를 달지 않습니다")
    }

    private fun record(call: String) {
        if (failing.any(call::startsWith)) error("$call 실패")
        calls += call
    }

    private data class Event(
        val type: String,
        val actorId: Long?,
        val failedStep: String? = null,
        val detail: String? = null,
        val backupKey: String? = null,
    )

    private fun reconciler() = ServingReconciler({ true }, deployment, appRuntimeRepository, lifecycleStateRepository, transactionTemplate)

    private fun executor() =
        OperationExecutor(
            { true },
            lifecycleStateRepository,
            operationResultRecorder,
            listOf(
                StopProcedure(deployment, backup, appRuntimeRepository, lifecycleStateService, notificationSender, entityManager, clock),
            ),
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
        detail: String,
        actorId: Long? = adminId,
    ) {
        assertEquals(Event("STOP_FAILED", actorId, failedStep, detail), lastEvent(appId))
        assertNull(lifecycleStateRepository.findRunningOperation(appId))
        assertEquals(AppStatus.OPERATING, status(appId))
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

    /** 자동 중지 결과 기록(수행자 없음)을 10/14에 남긴다. 10/13 알림 뒤라 그 알림에 대한 실패로 센다. */
    private fun insertEvent(
        appId: Long,
        type: String,
    ) {
        jdbcTemplate.update(
            "INSERT INTO lifecycle_event (app_id, event_type, failed_step, created_at) VALUES (?, ?::lifecycle_event_type, ?, ?)",
            appId,
            type,
            if (type == "STOP_FAILED") "BACKUP" else null,
            kst(10, 14),
        )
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
            "SELECT EXISTS (SELECT 1 FROM app_data_source WHERE app_id = ? AND granted_at IS NOT NULL)",
            Boolean::class.java,
            appId,
        ) == true

    private fun lastEvent(appId: Long): Event =
        jdbcTemplate.queryForObject(
            "SELECT event_type::text, actor_id, failed_step, detail, backup_key FROM lifecycle_event " +
                "WHERE app_id = ? ORDER BY lifecycle_event_id DESC LIMIT 1",
            {
                rs,
                _,
                ->
                Event(rs.getString(1), rs.getLong(2).takeUnless { rs.wasNull() }, rs.getString(3), rs.getString(4), rs.getString(5))
            },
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
