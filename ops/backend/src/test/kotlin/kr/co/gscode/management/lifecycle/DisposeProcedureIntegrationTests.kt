package kr.co.gscode.management.lifecycle

import jakarta.persistence.EntityManager
import kr.co.gscode.management.OpsIntegrationTest
import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.lifecycle.backup.AppBackup
import kr.co.gscode.management.lifecycle.backup.SharedAppTables
import kr.co.gscode.management.lifecycle.client.DeploymentRuntimeClient
import kr.co.gscode.management.lifecycle.domain.BackupTarget
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.domain.RunningOperation
import kr.co.gscode.management.lifecycle.repository.AppRuntimeRepository
import kr.co.gscode.management.lifecycle.repository.LifecycleStateRepository
import kr.co.gscode.management.lifecycle.service.DisposeProcedure
import kr.co.gscode.management.lifecycle.service.LifecycleStateService
import kr.co.gscode.management.lifecycle.service.OperationExecutor
import kr.co.gscode.management.lifecycle.service.OperationResultRecorder
import kr.co.gscode.management.lifecycle.service.OperationStarter
import kr.co.gscode.management.notification.service.NotificationSender
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.ConnectionCallback
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 폐기 절차(기능 명세서 9.3.9, ADR 0033)를 실제 PostgreSQL과 가짜 배포 플랫폼·공용 DB·백업으로 검증합니다.
 * 오늘은 2026-10-20(KST)로 고정하고, 실행기는 테스트마다 직접 만들어 동기로 실행합니다. 폐기는 정리 배치만 시작하므로 수행자는 없습니다.
 */
class DisposeProcedureIntegrationTests : OpsIntegrationTest() {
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

    private val clock = Clock.fixed(Instant.parse("2026-10-20T01:00:00Z"), ZoneId.of("Asia/Seoul"))

    /** 가짜들이 받은 호출을 순서대로 남긴다. */
    private val calls = mutableListOf<String>()

    /** 이 문자열로 시작하는 호출은 실패시킨다(예: "delete config"). */
    private val failing = mutableSetOf<String>()
    private val backup = RecordingBackup()
    private var adminId = 0L
    private var ownerId = 0L
    private var templateId = 0L
    private var appSeq = 0

    @BeforeEach
    fun setUp() {
        jdbcTemplate.execute(
            "TRUNCATE lifecycle_event, notification, publish_request_data_source, publish_request, app_data_source, data_source, app, " +
                "template, member RESTART IDENTITY CASCADE",
        )
        adminId = insertMember("ADMIN", "admin")
        ownerId = insertMember("DEVELOPER", "owner")
        templateId =
            insertReturningId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
    }

    @Nested
    inner class Succeed {
        @Test
        fun `FE_BE는 백업한 뒤 공용 DB의 앱 전용 테이블만 지워 DISPOSED가 된다(자원은 최종 정리 때 지움)`() {
            val appId = insertApp()
            linkPrivateTable(appId)

            dispose(appId)

            assertEquals(listOf("precheck SHARED_DB_TABLES", "backup SHARED_DB_TABLES", "drop tables"), calls)
            assertEquals(AppStatus.DISPOSED, status(appId))
            assertEquals(Event("DISPOSED", null, backupKey = "backup/$appId/1.dump"), lastEvent(appId))
        }

        @Test
        fun `FE_BE_DB와 테이블명이 없는 앱 전용 테이블은 지울 데이터가 없어 백업 없이 DISPOSED가 된다`() {
            val podDb = insertApp(type = "FE_BE_DB")
            val keyless = insertApp()
            linkPrivateTable(keyless, key = null)

            dispose(podDb)
            dispose(keyless)

            assertEquals(emptyList(), calls)
            assertEquals(listOf(AppStatus.DISPOSED, AppStatus.DISPOSED), listOf(status(podDb), status(keyless)))
        }

        @Test
        fun `데이터가 없는 앱은 아무것도 지우지 않고 DISPOSED가 된다`() {
            val appId = insertApp(type = "STATIC_WEBSITE")

            dispose(appId)

            assertEquals(emptyList(), calls)
            assertEquals(Event("DISPOSED", null), lastEvent(appId))
        }

        @Test
        fun `데이터가 없는 앱은 백업 저장소를 조회하지 않아 S3 장애에도 폐기한다`() {
            val appId = insertApp(type = "STATIC_WEBSITE")
            failing += "find backup"

            dispose(appId)

            assertEquals(Event("DISPOSED", null), lastEvent(appId))
            assertEquals(AppStatus.DISPOSED, status(appId))
        }

        @Test
        fun `2단계 전에 보관된 앱도 폐기한다`() {
            val appId = insertApp(type = "STATIC_WEBSITE", status = "ARCHIVED")

            dispose(appId)

            assertEquals(emptyList(), calls)
            assertEquals(AppStatus.DISPOSED, status(appId))
        }
    }

    @Nested
    inner class Fail {
        @Test
        fun `사전 점검이나 백업이 실패하면 아무것도 지우지 않고 STOPPED로 실패한다`() {
            val precheckFailed = insertApp()
            linkPrivateTable(precheckFailed)
            failing += "precheck"
            dispose(precheckFailed)
            assertEquals(
                Event("DISPOSE_FAILED", null, "PRECHECK", "백업 사전 점검(대상 접속, S3 쓰기)에 실패했습니다"),
                lastEvent(precheckFailed),
            )

            failing.clear()
            calls.clear()
            val backupFailed = dataApp()
            failing += "backup"
            dispose(backupFailed)

            assertEquals(listOf("precheck SHARED_DB_TABLES"), calls)
            assertEquals(Event("DISPOSE_FAILED", null, "BACKUP", "백업하지 못했습니다"), lastEvent(backupFailed))
            assertEquals(listOf(AppStatus.STOPPED, AppStatus.STOPPED), listOf(status(precheckFailed), status(backupFailed)))
            assertNull(lifecycleStateRepository.findRunningOperation(backupFailed))
        }

        @Test
        fun `백업 뒤 데이터 삭제가 실패하면 실패 기록에 백업 키를 남긴다`() {
            val appId = insertApp()
            linkPrivateTable(appId)
            failing += "drop tables"

            dispose(appId)

            assertEquals(listOf("precheck SHARED_DB_TABLES", "backup SHARED_DB_TABLES"), calls)
            assertEquals(
                Event("DISPOSE_FAILED", null, "DELETE_DATA", "공용 DB의 앱 전용 테이블을 지우지 못했습니다", "backup/$appId/1.dump"),
                lastEvent(appId),
            )
            assertEquals(AppStatus.STOPPED, status(appId))
        }

        @Test
        fun `실패한 뒤 다시 폐기하면 앞서 만든 백업을 다시 쓰고 처음부터 이어서 지운다`() {
            val appId = dataApp()
            failing += "drop tables"
            dispose(appId)
            failing.clear()
            calls.clear()

            dispose(appId)

            // 이미 일부를 지운 데이터로 새 백업을 만들지 않는다.
            assertEquals(listOf("drop tables"), calls)
            assertEquals(Event("DISPOSED", null, backupKey = "backup/$appId/1.dump"), lastEvent(appId))
        }

        @Test
        fun `앞선 시도의 백업을 다시 쓰면 백업 삭제일은 그 백업을 만든 날부터 센다`() {
            val appId = dataApp()
            failing += "drop tables"
            dispose(appId)
            failing.clear()
            // 앞선 시도가 5일 전(10.15)이었던 경우. S3는 백업을 만든 날부터 90일을 센다.
            backdateDisposeFailed(appId, "2026-10-15T10:00:00+09:00")

            dispose(appId)

            assertTrue(notices().last().content.contains("백업 삭제일: 2027-01-13"))
            val state = checkNotNull(lifecycleStateService.find(appId, LocalDate.of(2026, 10, 20)))
            assertEquals(LocalDate.of(2027, 1, 13), state.nextStageOn)
        }

        @Test
        fun `재시작했다가 다시 중지되거나 백업으로 복구됐으면 이전 시도의 백업은 쓰지 않는다`() {
            listOf("STOPPED", "RESTORED").forEachIndexed { i, again ->
                val appId = dataApp()
                failing += "drop tables"
                dispose(appId)
                failing.clear()
                calls.clear()
                jdbcTemplate.update("INSERT INTO lifecycle_event (app_id, event_type) VALUES (?, ?::lifecycle_event_type)", appId, again)

                dispose(appId)

                assertEquals(listOf("precheck SHARED_DB_TABLES", "backup SHARED_DB_TABLES", "drop tables"), calls)
                assertEquals(Event("DISPOSED", null, backupKey = "backup/$appId/${2 * i + 2}.dump"), lastEvent(appId))
            }
        }
    }

    /** 폐기 결과 알림(9.3.9, 9.4.1). 성공은 담당자와 관리자, 실패는 관리자만 받는다. */
    @Nested
    inner class Notify {
        @Test
        fun `비활성화가 끝나면 담당자와 관리자에게 백업 삭제일과 복구할 수 있는 기간을 알린다`() {
            dataApp()

            dispose(1)

            assertEquals(listOf(adminId, ownerId), notices().map { it.recipientId }.sorted())
            assertTrue(notices().all { it.title == "[비활성] app-1" })
            assertEquals(
                "중단 후 30일이 지나 비활성으로 바꿨습니다.\n앱 데이터를 백업한 뒤 지웠습니다.\n백업 삭제일: 2027-01-18\n" +
                    "그 전날까지 관리자에게 복구를 요청할 수 있고, 그날 앱 주소·실행 자원을 지웁니다.",
                notices().first().content,
            )
        }

        @Test
        fun `백업이 없으면 백업할 데이터가 없다고 하고 최종 정리일을 알린다`() {
            val appId = insertApp(type = "STATIC_WEBSITE")

            dispose(appId)

            assertTrue(notices().all { it.content.contains("\n백업할 앱 데이터가 없습니다.\n최종 정리일: 2027-01-18\n") })
        }

        @Test
        fun `백업 뒤 단계에서 실패하면 관리자에게만 재시작하지 말고 기다리라고 알린다`() {
            val appId = dataApp()
            failing += "drop tables"

            dispose(appId)

            assertEquals(
                listOf(
                    Notice(
                        adminId,
                        "[비활성 실패] app-1",
                        "실패 단계: 데이터 삭제\n원인: 공용 DB의 앱 전용 테이블을 지우지 못했습니다\n" +
                            "앱은 중단 상태로 남아 있고, 다음 정리 배치(00:30)에서 다시 비활성화합니다. " +
                            "이미 지운 데이터는 되돌릴 수 없으니, 재시작하지 말고 비활성화가 끝나기를 기다리세요.",
                    ),
                ),
                notices(),
            )
        }
    }

    /** 배포 플랫폼 가짜. 비활성화는 데이터 볼륨 삭제만 쓴다(자원 제거·설정 삭제는 최종 정리). */
    private inner class RecordingDeployment : DeploymentRuntimeClient {
        override fun cancelReview(
            projectId: Long,
            reason: String,
            actorId: Long?,
        ) = error("폐기는 심사 취소를 요청하지 않습니다")

        override fun setExecution(
            projectId: Long,
            env: AppEnv,
            running: Boolean,
        ) = error("폐기는 실행을 바꾸지 않습니다")

        override fun deleteResources(projectId: Long) = error("비활성화는 자원을 지우지 않습니다")

        override fun deleteDataVolume(projectId: Long) = record("delete volume")

        override fun deleteConfig(projectId: Long) = error("비활성화는 앱 설정을 지우지 않습니다")

        override fun checkRestart(projectId: Long) = error("비활성화는 재시작 전 점검을 하지 않습니다")

        override fun startupFailure(
            projectId: Long,
            env: AppEnv,
            since: OffsetDateTime,
        ) = error("비활성화는 기동을 기다리지 않습니다")
    }

    /** 공용 DB 가짜. */
    private inner class RecordingTables : SharedAppTables {
        override fun drop(appId: Long) = record("drop tables")
    }

    /** 백업 가짜. 같은 작업(시작 기록)이면 처음 만든 키를 돌려주고, 키에는 새로 만든 순서를 붙인다. */
    private inner class RecordingBackup : AppBackup {
        private var created = 0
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

        override fun findBackup(operation: RunningOperation): String? {
            check("find backup" !in failing) { "백업 조회 실패" }
            return keys[operation.startedEventId]
        }

        override fun precheckRestore(
            appId: Long,
            key: String,
            target: BackupTarget,
        ) = error("비활성화는 복구하지 않습니다")

        override fun restore(
            appId: Long,
            key: String,
            target: BackupTarget,
        ) = error("비활성화는 복구하지 않습니다")
    }

    private fun record(call: String) {
        if (failing.any(call::startsWith)) error("$call 실패")
        calls += call
    }

    /** 기록은 고칠 수 없게 막혀 있어(트리거) 테스트에서만 복제 역할로 우회해 시각을 앞당긴다. */
    private fun backdateDisposeFailed(
        appId: Long,
        at: String,
    ) {
        jdbcTemplate.execute(
            ConnectionCallback { connection ->
                connection.createStatement().use {
                    it.execute(
                        "SET session_replication_role = replica; " +
                            "UPDATE lifecycle_event SET created_at = '$at' WHERE app_id = $appId AND event_type = 'DISPOSE_FAILED'; " +
                            "SET session_replication_role = origin",
                    )
                }
            },
        )
    }

    /** 정리 배치가 폐기를 시작하고(수행자 없음) 실행기를 한 번 돌린다. */
    private fun dispose(appId: Long) {
        operationStarter.start(appId, Operation.DISPOSE, null, null)
        OperationExecutor(
            { true },
            lifecycleStateRepository,
            operationResultRecorder,
            listOf(
                DisposeProcedure(
                    RecordingDeployment(),
                    RecordingTables(),
                    backup,
                    appRuntimeRepository,
                    lifecycleStateService,
                    notificationSender,
                    entityManager,
                    clock,
                ),
            ),
            { it.run() },
            clock,
        ).poll()
    }

    private data class Event(
        val type: String,
        val actorId: Long?,
        val failedStep: String? = null,
        val detail: String? = null,
        val backupKey: String? = null,
    )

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

    /** 실패 기록 뒤에 다시 시작하면 시작 기록이 마지막이 되므로, 시작 기록이 아닌 마지막 기록을 읽는다. */
    private fun lastEvent(appId: Long): Event =
        jdbcTemplate.queryForObject(
            "SELECT event_type::text, actor_id, failed_step, detail, backup_key FROM lifecycle_event " +
                "WHERE app_id = ? AND event_type <> 'DISPOSE_STARTED' ORDER BY lifecycle_event_id DESC LIMIT 1",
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
            "INSERT INTO member (name, sso_subject, email, role) VALUES (?, ?, ?, ?::member_role) RETURNING member_id",
            name,
            "sso-$name",
            "$name@example.com",
            role,
        )

    /** 중지된 앱을 만든다. [status]가 `ARCHIVED`면 2단계 전에 보관된 앱이다. */
    private fun insertApp(
        type: String = "FE_BE",
        status: String = "STOPPED",
    ): Long {
        appSeq += 1
        val name = "app-$appSeq"
        return insertReturningId(
            "INSERT INTO app (name, type, category, owner_id, template_id, status, domain, deploy_image_name) " +
                "VALUES (?, ?::app_type, 'DASHBOARD', ?, ?, ?::app_status, ?, ?) RETURNING app_id",
            name,
            type,
            ownerId,
            templateId,
            status,
            name,
            "img:prod",
        )
    }

    /** 백업 대상(공용 DB 앱 전용 테이블)이 있는 앱. */
    private fun dataApp(): Long = insertApp().also { linkPrivateTable(it) }

    /**
     * 공용 DB 앱 전용 테이블 데이터 소스를 연결한다. 권한은 중지 때 회수돼 비어 있다.
     * [key](테이블명)가 없으면 백업·삭제할 테이블을 알 수 없어 백업 대상이 아니다.
     */
    private fun linkPrivateTable(
        appId: Long,
        key: String? = "app_data.t$appId",
    ) {
        val dataSourceId =
            insertReturningId(
                "INSERT INTO data_source (target, key, permission, display_name) " +
                    "VALUES ('SHARED_RDBMS', ?, ARRAY['PRIVATE_APP_TABLE']::data_source_permission[], ?) RETURNING data_source_id",
                key,
                "shared-$appId",
            )
        jdbcTemplate.update("INSERT INTO app_data_source (app_id, data_source_id) VALUES (?, ?)", appId, dataSourceId)
    }
}
