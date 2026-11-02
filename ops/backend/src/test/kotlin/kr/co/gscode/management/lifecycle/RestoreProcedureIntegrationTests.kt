package kr.co.gscode.management.lifecycle

import jakarta.persistence.EntityManager
import kr.co.gscode.management.OpsIntegrationTest
import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.lifecycle.backup.AppBackup
import kr.co.gscode.management.lifecycle.domain.BackupTarget
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.domain.RunningOperation
import kr.co.gscode.management.lifecycle.repository.AppRuntimeRepository
import kr.co.gscode.management.lifecycle.repository.LifecycleStateRepository
import kr.co.gscode.management.lifecycle.service.LifecycleStateService
import kr.co.gscode.management.lifecycle.service.OperationExecutor
import kr.co.gscode.management.lifecycle.service.OperationResultRecorder
import kr.co.gscode.management.lifecycle.service.OperationStarter
import kr.co.gscode.management.lifecycle.service.RestoreProcedure
import kr.co.gscode.management.notification.service.NotificationSender
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.assertEquals

/**
 * 백업 복구 절차(기능 명세서 9.3.12)를 실제 PostgreSQL과 가짜 백업으로 검증합니다.
 * 오늘은 2026-10-20(KST)로 고정하고, 실행기는 테스트마다 직접 만들어 동기로 실행합니다.
 */
class RestoreProcedureIntegrationTests : OpsIntegrationTest() {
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

    /** 백업 가짜가 받은 호출 */
    private val calls = mutableListOf<String>()

    /** 이 문자열로 시작하는 호출은 실패시킨다. */
    private val failing = mutableSetOf<String>()
    private var adminId = 0L
    private var ownerId = 0L
    private var templateId = 0L
    private var appSeq = 0

    @BeforeEach
    fun setUp() {
        jdbcTemplate.execute(
            "TRUNCATE lifecycle_event, notification, publish_request_access_member, publish_request_access_department, " +
                "publish_request_data_source, publish_request, app_data_source, data_source, app, " +
                "template, member RESTART IDENTITY CASCADE",
        )
        adminId = insertMember("ADMIN", "admin")
        ownerId = insertMember("DEVELOPER", "owner")
        templateId =
            insertReturningId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
    }

    @Test
    fun `마지막 비활성화의 백업으로 데이터를 되살려 중단 상태로 돌리고 담당자와 관리자에게 알린다`() {
        val appId = disposedApp(backupKey = "backup/1/20261001003000.dump")

        restore(appId)

        assertEquals(
            listOf("precheck backup/1/20261001003000.dump SHARED_DB_TABLES", "restore backup/1/20261001003000.dump SHARED_DB_TABLES"),
            calls,
        )
        assertEquals(AppStatus.STOPPED, status(appId))
        assertEquals("RESTORED" to "backup/1/20261001003000.dump", lastEvent(appId).let { it.type to it.backupKey })
        assertEquals(listOf(adminId, ownerId), notices().map { it.recipientId }.sorted())
        assertEquals(
            Notice(
                adminId,
                "[비활성 복구] app-1",
                "관리자가 백업으로 복구했습니다. 앱은 중단 상태이고, 재시작하면 다시 쓸 수 있습니다.\n" +
                    "복구한 관리자: admin\n삭제 예정일: 2027-01-18",
            ),
            notices().single { it.recipientId == adminId },
        )
    }

    @Test
    fun `백업할 데이터가 없던 앱은 데이터 복구 없이 중단 상태로 돌린다`() {
        val appId = disposedApp(type = "STATIC_WEBSITE")

        restore(appId)

        assertEquals(emptyList(), calls)
        assertEquals(AppStatus.STOPPED, status(appId))
    }

    @Test
    fun `같은 이름이나 도메인을 쓰는 다른 앱이 있으면 사전 점검에서 실패하고 비활성으로 남는다`() {
        val appId = disposedApp(backupKey = "backup/1/a.dump")
        insertApp(name = "app-1", domain = "other", status = "OPERATING")

        restore(appId)

        assertEquals(emptyList(), calls)
        assertEquals(AppStatus.DISPOSED, status(appId))
        assertEquals(
            Event("RESTORE_FAILED", "PRECHECK", "같은 이름이나 도메인을 쓰는 다른 앱이 있어 복구할 수 없습니다"),
            lastEvent(appId).let { Event(it.type, it.failedStep, it.detail) },
        )
    }

    @Test
    fun `데이터 복구가 실패하면 관리자에게 알리고, 비활성으로 남아 다시 복구할 수 있다`() {
        val appId = disposedApp(backupKey = "backup/1/a.dump")
        failing += "restore"

        restore(appId)

        assertEquals(AppStatus.DISPOSED, status(appId))
        assertEquals(
            Event("RESTORE_FAILED", "RESTORE_DATA", "백업으로 데이터를 되살리지 못했습니다"),
            lastEvent(appId).let { Event(it.type, it.failedStep, it.detail) },
        )
        assertEquals(
            listOf(
                Notice(
                    adminId,
                    "[비활성 복구 실패] app-1",
                    "실패 단계: 데이터 복구\n원인: 백업으로 데이터를 되살리지 못했습니다\n" +
                        "앱은 비활성 상태로 남아 있고, 백업 삭제일 전날까지 다시 복구할 수 있습니다.",
                ),
            ),
            notices(),
        )

        failing.clear()
        restore(appId)

        assertEquals(AppStatus.STOPPED, status(appId))
    }

    @Test
    fun `복구한 뒤 배포 플랫폼에서 지운 앱은 다시 복구할 수 없다`() {
        val appId = disposedApp(backupKey = "backup/1/a.dump")
        restore(appId)
        jdbcTemplate.update("UPDATE app SET status = 'DISPOSED' WHERE app_id = ?", appId)

        assertEquals(false, lifecycleStateService.find(appId, LocalDate.of(2026, 10, 20))?.restorable)
    }

    @Test
    fun `복구한 뒤 백업 없이 다시 비활성화하면 백업 삭제일은 지난 백업이 아니라 이번 비활성일부터 센다`() {
        val appId = insertApp(name = "again", domain = "again", status = "DISPOSED")
        listOf(
            "DISPOSED" to "backup/1/old.dump" to "2026-06-01T10:00:00+09:00",
            "RESTORED" to "backup/1/old.dump" to "2026-06-10T10:00:00+09:00",
            "DISPOSED" to null to "2026-07-10T10:00:00+09:00",
        ).forEach { (event, at) ->
            jdbcTemplate.update(
                "INSERT INTO lifecycle_event (app_id, event_type, backup_key, created_at) VALUES (?, ?::lifecycle_event_type, ?, ?::timestamptz)",
                appId,
                event.first,
                event.second,
                at,
            )
        }

        val state = checkNotNull(lifecycleStateService.find(appId, LocalDate.of(2026, 7, 15)))

        assertEquals(LocalDate.of(2026, 10, 8), state.nextStageOn)
        assertEquals(null, state.latestBackup)
        assertEquals(true, state.canRestore(LocalDate.of(2026, 7, 15)))
    }

    /** 백업 가짜. 사전 점검과 복구 호출을 남긴다. */
    private inner class RecordingBackup : AppBackup {
        override fun precheck(
            appId: Long,
            target: BackupTarget,
        ) = error("복구는 새로 백업하지 않습니다")

        override fun backup(
            operation: RunningOperation,
            target: BackupTarget,
        ): String = error("복구는 새로 백업하지 않습니다")

        override fun findBackup(operation: RunningOperation): String? = error("복구는 작업의 백업을 찾지 않습니다")

        override fun precheckRestore(
            appId: Long,
            key: String,
            target: BackupTarget,
        ) = record("precheck $key $target")

        override fun restore(
            appId: Long,
            key: String,
            target: BackupTarget,
        ) = record("restore $key $target")
    }

    private fun record(call: String) {
        if (failing.any(call::startsWith)) error("$call 실패")
        calls += call
    }

    /** 관리자가 복구를 시작하고 실행기를 한 번 돌린다. */
    private fun restore(appId: Long) {
        operationStarter.start(appId, Operation.RESTORE, adminId, null)
        OperationExecutor(
            { true },
            lifecycleStateRepository,
            operationResultRecorder,
            listOf(
                RestoreProcedure(
                    RecordingBackup(),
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
        val failedStep: String?,
        val detail: String?,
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

    private fun lastEvent(appId: Long): Event =
        jdbcTemplate.queryForObject(
            "SELECT event_type::text, failed_step, detail, backup_key FROM lifecycle_event " +
                "WHERE app_id = ? AND event_type <> 'RESTORE_STARTED' ORDER BY lifecycle_event_id DESC LIMIT 1",
            { rs, _ -> Event(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)) },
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

    /**
     * 정리 배치가 비활성화한 앱. [backupKey]가 있으면 공용 DB 앱 전용 테이블을 연결하고 그 백업을 비활성화 기록에 남긴다.
     */
    private fun disposedApp(
        type: String = "FE_BE",
        backupKey: String? = null,
    ): Long {
        appSeq += 1
        val appId = insertApp(name = "app-$appSeq", domain = "app-$appSeq", status = "DISPOSED", type = type)
        if (backupKey != null) linkPrivateTable(appId)
        jdbcTemplate.update(
            "INSERT INTO lifecycle_event (app_id, event_type, backup_key) VALUES (?, 'DISPOSED', ?)",
            appId,
            backupKey,
        )
        return appId
    }

    private fun insertApp(
        name: String,
        domain: String,
        status: String,
        type: String = "FE_BE",
    ): Long =
        insertReturningId(
            "INSERT INTO app (name, type, category, owner_id, template_id, status, domain, deploy_image_name) " +
                "VALUES (?, ?::app_type, 'DASHBOARD', ?, ?, ?::app_status, ?, 'img:prod') RETURNING app_id",
            name,
            type,
            ownerId,
            templateId,
            status,
            domain,
        )

    private fun linkPrivateTable(appId: Long) {
        val dataSourceId =
            insertReturningId(
                "INSERT INTO data_source (target, key, permission, display_name) " +
                    "VALUES ('SHARED_RDBMS', ?, ARRAY['PRIVATE_APP_TABLE']::data_source_permission[], ?) RETURNING data_source_id",
                "app_data.t$appId",
                "shared-$appId",
            )
        jdbcTemplate.update("INSERT INTO app_data_source (app_id, data_source_id) VALUES (?, ?)", appId, dataSourceId)
    }
}
