package kr.co.gscode.management.lifecycle

import jakarta.persistence.EntityManager
import kr.co.gscode.management.OpsIntegrationTest
import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.lifecycle.backup.AppBackup
import kr.co.gscode.management.lifecycle.backup.SharedAppTables
import kr.co.gscode.management.lifecycle.client.DeploymentRuntimeClient
import kr.co.gscode.management.lifecycle.client.ServingMode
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
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 폐기 절차(기능 명세서 9.3.9)를 실제 PostgreSQL과 가짜 배포 플랫폼·공용 DB·백업으로 검증합니다.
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
        fun `FE_BE는 공용 DB의 앱 전용 테이블과 설정을 지우고 백업에 폐기 표시를 한 뒤 DISPOSED가 된다`() {
            val appId = insertApp()
            linkPrivateTable(appId)

            dispose(appId)

            assertEquals(listOf("drop tables", "delete config", "tag backup"), calls)
            assertEquals(AppStatus.DISPOSED, status(appId))
            assertEquals(Event("DISPOSED", null), lastEvent(appId))
        }

        @Test
        fun `FE_BE_DB는 배포 플랫폼에 데이터 볼륨 삭제를 요청한다`() {
            val appId = insertApp(type = "FE_BE_DB")

            dispose(appId)

            assertEquals(listOf("delete volume", "delete config", "tag backup"), calls)
            assertEquals(AppStatus.DISPOSED, status(appId))
        }

        @Test
        fun `데이터가 없는 앱은 설정만 지운다`() {
            val appId = insertApp(type = "STATIC_WEBSITE")

            dispose(appId)

            assertEquals(listOf("delete config", "tag backup"), calls)
            assertEquals(AppStatus.DISPOSED, status(appId))
        }
    }

    @Nested
    inner class Fail {
        @Test
        fun `설정 삭제가 실패하면 지운 데이터는 두고 ARCHIVED로 실패한다`() {
            val appId = insertApp()
            linkPrivateTable(appId)
            failing += "delete config"

            dispose(appId)

            assertEquals(listOf("drop tables"), calls)
            assertEquals(Event("DISPOSE_FAILED", null, "DELETE_DATA", "배포 플랫폼에 앱 설정 삭제를 요청하지 못했습니다"), lastEvent(appId))
            assertNull(lifecycleStateRepository.findRunningOperation(appId))
            assertEquals(AppStatus.ARCHIVED, status(appId))
        }

        @Test
        fun `백업 폐기 표시가 실패하면 TAG_BACKUP으로 실패한다`() {
            val appId = insertApp(type = "FE_BE_DB")
            failing += "tag backup"

            dispose(appId)

            assertEquals(Event("DISPOSE_FAILED", null, "TAG_BACKUP", "백업에 폐기 표시를 하지 못했습니다"), lastEvent(appId))
            assertEquals(AppStatus.ARCHIVED, status(appId))
        }

        @Test
        fun `실패한 뒤 다시 폐기하면 처음부터 다시 요청해 이어서 지운다`() {
            val appId = insertApp(type = "FE_BE_DB")
            failing += "delete config"
            dispose(appId)
            failing.clear()

            dispose(appId)

            assertEquals(listOf("delete volume", "delete volume", "delete config", "tag backup"), calls)
            assertEquals(AppStatus.DISPOSED, status(appId))
        }
    }

    /** 폐기 결과 알림(9.3.9, 9.4.1). 성공은 담당자와 관리자, 실패는 관리자만 받는다. */
    @Nested
    inner class Notify {
        @Test
        fun `폐기가 끝나면 담당자와 관리자에게 백업 삭제 예정일을 알린다`() {
            val appId = insertApp(type = "FE_BE_DB")
            jdbcTemplate.update(
                "INSERT INTO lifecycle_event (app_id, event_type, backup_key, created_at) VALUES (?, 'STOPPED', ?, '2026-07-01T10:00:00+09:00')",
                appId,
                "backup/$appId/20260701100000.dump",
            )

            dispose(appId)

            assertEquals(listOf(adminId, ownerId), notices().map { it.recipientId }.sorted())
            assertTrue(notices().all { it.title == "[폐기] app-1" })
            assertEquals(
                "보관 후 60일이 지나 폐기했습니다.\n앱 데이터와 설정을 지웠고, 되돌릴 수 없습니다.\n백업 삭제 예정일: 2027-01-18",
                notices().first().content,
            )
        }

        @Test
        fun `백업이 없으면 백업 없음으로 알린다`() {
            val appId = insertApp(type = "STATIC_WEBSITE")

            dispose(appId)

            assertTrue(notices().all { it.content.endsWith("\n백업: 없음") })
        }

        @Test
        fun `폐기가 실패하면 관리자에게만 다음 배치에서 다시 폐기한다고 알린다`() {
            val appId = insertApp(type = "FE_BE_DB")
            failing += "delete volume"

            dispose(appId)

            assertEquals(
                listOf(
                    Notice(
                        adminId,
                        "[폐기 실패] app-1",
                        "실패 단계: 데이터 삭제\n원인: 배포 플랫폼에 데이터 볼륨 삭제를 요청하지 못했습니다\n" +
                            "앱은 보관 상태로 남아 있고, 다음 정리 배치(00:30)에서 다시 폐기합니다. 이미 지운 데이터는 되돌릴 수 없습니다.",
                    ),
                ),
                notices(),
            )
        }
    }

    /** 배포 플랫폼 가짜. 폐기는 데이터 볼륨·설정 삭제만 쓴다. */
    private inner class RecordingDeployment : DeploymentRuntimeClient {
        override fun cancelReview(
            projectId: Long,
            reason: String,
            actorId: Long?,
        ) = error("폐기는 심사 취소를 요청하지 않습니다")

        override fun switchServing(
            projectId: Long,
            env: AppEnv,
            mode: ServingMode,
        ) = error("폐기는 서빙을 바꾸지 않습니다")

        override fun setExecution(
            projectId: Long,
            env: AppEnv,
            running: Boolean,
        ) = error("폐기는 실행을 바꾸지 않습니다")

        override fun deleteResources(
            projectId: Long,
            env: AppEnv,
        ) = error("폐기는 실행 자원을 지우지 않습니다(보관 때 지움)")

        override fun redeploy(
            projectId: Long,
            env: AppEnv,
        ) = error("폐기는 재배포하지 않습니다")

        override fun deleteDataVolume(projectId: Long) = record("delete volume")

        override fun deleteConfig(projectId: Long) = record("delete config")

        override fun servingOf(projectId: Long): Map<AppEnv, ServingMode> = emptyMap()
    }

    /** 공용 DB 가짜. */
    private inner class RecordingTables : SharedAppTables {
        override fun drop(appId: Long) = record("drop tables")
    }

    /** 백업 가짜. 폐기는 폐기 표시만 쓴다. */
    private inner class RecordingBackup : AppBackup {
        override fun precheck(
            appId: Long,
            target: BackupTarget,
        ) = error("폐기는 백업하지 않습니다")

        override fun backup(
            operation: RunningOperation,
            target: BackupTarget,
        ) = error("폐기는 백업하지 않습니다")

        override fun findBackup(operation: RunningOperation) = error("폐기는 백업하지 않습니다")

        override fun tagDisposed(appId: Long) = record("tag backup")
    }

    private fun record(call: String) {
        if (failing.any(call::startsWith)) error("$call 실패")
        calls += call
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
        val actorId: Long?,
        val failedStep: String? = null,
        val detail: String? = null,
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
            "SELECT event_type::text, actor_id, failed_step, detail FROM lifecycle_event " +
                "WHERE app_id = ? AND event_type <> 'DISPOSE_STARTED' ORDER BY lifecycle_event_id DESC LIMIT 1",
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

    /** 보관된 앱을 만든다. 보관 때 실행 자원을 지웠으므로 배포 이미지 열은 그대로 둔다. */
    private fun insertApp(type: String = "FE_BE"): Long {
        appSeq += 1
        val name = "app-$appSeq"
        return insertReturningId(
            "INSERT INTO app (name, type, category, owner_id, template_id, status, domain, deploy_image_name) " +
                "VALUES (?, ?::app_type, 'DASHBOARD', ?, ?, 'ARCHIVED', ?, 'img:prod') RETURNING app_id",
            name,
            type,
            ownerId,
            templateId,
            name,
        )
    }

    /** FE_BE의 백업 대상(공용 DB 앱 전용 테이블)이 되게 데이터 소스를 연결한다. 권한은 중지 때 회수돼 비어 있다. */
    private fun linkPrivateTable(appId: Long) {
        val dataSourceId =
            insertReturningId(
                "INSERT INTO data_source (target, permission, display_name) " +
                    "VALUES ('SHARED_RDBMS', ARRAY['PRIVATE_APP_TABLE']::data_source_permission[], ?) RETURNING data_source_id",
                "shared-$appId",
            )
        jdbcTemplate.update("INSERT INTO app_data_source (app_id, data_source_id) VALUES (?, ?)", appId, dataSourceId)
    }
}
