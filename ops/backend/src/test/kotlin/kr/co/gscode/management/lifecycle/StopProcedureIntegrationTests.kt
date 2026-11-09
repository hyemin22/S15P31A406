package kr.co.gscode.management.lifecycle

import jakarta.persistence.EntityManager
import kr.co.gscode.common.notification.NotificationSentEvent
import kr.co.gscode.common.notification.TeamsWorkflowChannel
import kr.co.gscode.management.OpsIntegrationTest
import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.health.service.AppHealthService
import kr.co.gscode.management.lifecycle.backup.AppBackup
import kr.co.gscode.management.lifecycle.backup.FakeAppBackup
import kr.co.gscode.management.lifecycle.client.DeploymentRejectedException
import kr.co.gscode.management.lifecycle.client.DeploymentRuntimeClient
import kr.co.gscode.management.lifecycle.domain.BackupTarget
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.domain.RunningOperation
import kr.co.gscode.management.lifecycle.repository.AppRuntimeRepository
import kr.co.gscode.management.lifecycle.repository.LifecycleStateRepository
import kr.co.gscode.management.lifecycle.service.ExecutionProgress
import kr.co.gscode.management.lifecycle.service.LifecycleStateService
import kr.co.gscode.management.lifecycle.service.OperationExecutor
import kr.co.gscode.management.lifecycle.service.OperationResultRecorder
import kr.co.gscode.management.lifecycle.service.OperationStarter
import kr.co.gscode.management.lifecycle.service.StartResult
import kr.co.gscode.management.lifecycle.service.StopProcedure
import kr.co.gscode.management.notification.service.NotificationSender
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.event.ApplicationEvents
import org.springframework.test.context.event.RecordApplicationEvents
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 중지 절차(기능 명세서 9.3.6)를 실제 PostgreSQL과 가짜 배포 플랫폼·백업으로 검증합니다. 앱 주소는 인증 서버가 닫으므로 서빙 전환 호출이 없습니다.
 * 오늘은 2026-10-20(KST)로 고정하고, 실행기는 테스트마다 직접 만들어 동기로 실행합니다.
 */
@RecordApplicationEvents
class StopProcedureIntegrationTests : OpsIntegrationTest() {
    @Autowired
    lateinit var applicationEvents: ApplicationEvents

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
    lateinit var progress: ExecutionProgress

    @Autowired
    lateinit var appHealthService: AppHealthService

    private val clock = Clock.fixed(Instant.parse("2026-10-20T01:00:00Z"), ZoneId.of("Asia/Seoul"))

    /** 배포 플랫폼·백업 가짜가 받은 호출을 순서대로 남긴다. */
    private val calls = mutableListOf<String>()

    /** 이 문자열로 시작하는 호출은 실패시킨다(예: "cancel", "execution PROD false"). */
    private val failing = mutableSetOf<String>()
    private val deployment = RecordingDeployment()
    private val snapshots = mutableMapOf<Long, String>()
    private var failAfterDrop = false
    private val backup =
        object : AppBackup by FakeAppBackup(clock) {
            override fun precheck(
                appId: Long,
                target: BackupTarget,
            ) = record("precheck $target")

            override fun backup(
                operation: RunningOperation,
                target: BackupTarget,
            ): String {
                record("backup $target")
                return snapshots.getOrPut(operation.startedEventId) { "stopped/${operation.appId}/${operation.startedEventId}.dump" }
            }

            override fun findBackup(operation: RunningOperation): String? = snapshots[operation.startedEventId]
        }
    private var adminId = 0L
    private var ownerId = 0L
    private var templateId = 0L
    private var appSeq = 0

    @BeforeEach
    fun setUp() {
        jdbcTemplate.execute(
            "TRUNCATE lifecycle_event, publish_request_access_member, publish_request_access_department, " +
                "publish_request_data_source, publish_request, app_data_source, data_source, app, template, member " +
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
        fun `실행과 쓰기를 막고 백업을 만든 뒤 앱 DB를 지우고 중단 백업 키를 기록한다`() {
            val appId = databaseApp()
            stop(appId)
            assertEquals(listOf("precheck APP_DB", "execution PROD false", "quiesce", "backup APP_DB", "delete DB"), calls)
            assertEquals(AppStatus.STOPPED, status(appId))
            assertEquals(1, snapshots.size)
            assertEquals(snapshots.values.single(), lastEvent(appId).backupKey)
            assertEquals(
                "DROPPED",
                jdbcTemplate.queryForObject("SELECT status::text FROM app_database WHERE app_id = ?", String::class.java, appId),
            )
        }

        @Test
        fun `중단을 마치면 헬스 기록을 지워 다시 운영될 때 기동 중부터 시작한다`() {
            val appId = databaseApp()
            // 장애 알림까지 보낸 PROD 헬스 기록
            jdbcTemplate.update(
                "INSERT INTO app_health (app_id, env, health, consecutive_failures, changed_at, alert_sent) " +
                    "VALUES (?, 'PROD', 'UNHEALTHY', 5, now(), true)",
                appId,
            )

            stop(appId)

            assertEquals(AppStatus.STOPPED, status(appId))
            assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM app_health WHERE app_id = ?", Int::class.java, appId))
        }

        @Test
        fun `DB 삭제 응답을 잃어도 같은 백업으로 역할과 접속 수단 정리를 다시 요청한다`() {
            val appId = databaseApp()
            failAfterDrop = true
            stop(appId)
            assertEquals(Operation.STOP, lifecycleStateRepository.findRunningOperation(appId)?.operation)
            executor().poll()
            assertEquals(1, calls.count { it == "backup APP_DB" })
            assertEquals(2, calls.count { it == "delete DB" })
            assertEquals(AppStatus.STOPPED, status(appId))
            assertEquals(snapshots.values.single(), lastEvent(appId).backupKey)
        }

        @Test
        fun `백업 실패는 DB를 지우거나 앱 접근을 다시 열지 않고 재시도한다`() {
            val appId = databaseApp()
            failing += "backup"
            stop(appId)
            assertFalse(calls.contains("delete DB"))
            assertEquals(
                "ACTIVE",
                jdbcTemplate.queryForObject("SELECT status::text FROM app_database WHERE app_id = ?", String::class.java, appId),
            )
            assertEquals(Operation.STOP, lifecycleStateRepository.findRunningOperation(appId)?.operation)
            failing.clear()
            executor().poll()
            assertEquals(AppStatus.STOPPED, status(appId))
        }

        @Test
        fun `오늘 접속이 아직 앱 마지막 접속 시각에 반영되지 않았어도 자동 중단하지 않는다`() {
            val appId = autoStopTarget()
            jdbcTemplate.update(
                "INSERT INTO app_daily_access(app_id,env,member_id,access_date,last_accessed_at) VALUES (?,'PROD',?,?,?)",
                appId,
                ownerId,
                LocalDate.now(clock),
                OffsetDateTime.now(clock),
            )
            stop(appId, actorId = null)
            assertEquals(AppStatus.OPERATING, status(appId))
            assertEquals("STOP_FAILED", lastEvent(appId).type)
            assertEquals(emptyList(), calls)
        }

        @Test
        fun `백업 대상이 있어도 백업하지 않고 실행을 멈추고 권한을 회수해 STOPPED가 된다`() {
            val appId = insertApp(type = "FE_BE", dev = true, prod = true)
            linkDataSource(appId, "SHARED_RDBMS", "PRIVATE_APP_TABLE") // FE_BE의 백업 대상(공용 DB 앱 전용 테이블). 백업은 폐기 직전에 한다

            stop(appId)

            assertEquals(listOf("execution DEV false", "execution PROD false"), calls)
            assertEquals(AppStatus.STOPPED, status(appId))
            assertFalse(hasGrantedAccess(appId))
            assertEquals(Event("STOPPED", adminId), lastEvent(appId))
        }

        @Test
        fun `승인 대기 중인 공개 요청이 있으면 사유를 붙여 취소를 요청한다`() {
            val appId = insertApp(prod = true)
            insertPendingReview(appId)

            stop(appId)

            assertEquals("cancel 앱 중단으로 자동 취소: 미사용 by $adminId", calls.first())
            assertEquals(AppStatus.STOPPED, status(appId))
        }

        @Test
        fun `백업 대상도 실행도 없는 정적 앱은 배포 플랫폼 호출 없이 백업 키 없이 중지된다`() {
            val appId = insertApp(type = "STATIC_WEBSITE", prod = true)

            stop(appId)

            assertEquals(emptyList<String>(), calls)
            assertEquals(Event("STOPPED", adminId), lastEvent(appId))
        }

        @Test
        fun `배포가 없는 앱은 실행 정지를 건너뛴다`() {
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
        fun `배포 플랫폼이 백업 대상이 공개 주소의 DB와 다르다고 거절하면 실행을 멈추기 전에 그 이유로 실패로 닫는다`() {
            val appId = databaseApp()
            failing += "precheck rejected"

            stop(appId)

            assertEquals(emptyList<String>(), calls)
            assertTrue(snapshots.isEmpty())
            assertFailed(appId, "PRECHECK", PRECHECK_REJECTED)
        }

        @Test
        fun `사전 점검 호출이 실패하면 실행을 멈추기 전에 실패로 닫는다`() {
            val appId = databaseApp()
            failing += "precheck"

            stop(appId)

            assertEquals(emptyList<String>(), calls)
            assertFailed(appId, "PRECHECK", "앱 DB 백업 사전 점검에 실패했습니다")
        }

        @Test
        fun `공개 승인을 반영하는 중이면 중단을 시작하지 않는다`() {
            val appId = insertApp(prod = true)
            insertPromotingReview(appId)

            assertEquals(StartResult.Promoting, operationStarter.start(appId, Operation.STOP, adminId, "미사용"))

            assertNull(lifecycleStateRepository.findRunningOperation(appId))
            assertEquals(emptyList<String>(), calls)
        }

        @Test
        fun `시작한 뒤 공개 승인 전환이 보이면 실행을 멈추거나 DB를 지우지 않고 실패로 닫는다`() {
            val appId = insertApp(prod = true)
            operationStarter.start(appId, Operation.STOP, adminId, "미사용")
            // 리더가 바뀌어 다시 실행하는 등 시작 뒤에 전환이 보이는 경우에도 단계가 막는다.
            insertPromotingReview(appId)

            executor().poll()

            assertEquals(emptyList<String>(), calls)
            assertFailed(appId, "CANCEL_REVIEW", "공개 승인한 앱 DB를 전환하는 중이라 중단할 수 없습니다. 전환이 끝난 뒤 다시 중단하세요")
        }

        @Test
        fun `자동 중지 중에 대상에서 빠지면 실행을 멈추지 않고 실패로 닫는다`() {
            val appId = insertApp(prod = true, lastAccessedAt = kst(10, 19))

            stop(appId, actorId = null)

            assertEquals(emptyList<String>(), calls)
            assertFailed(appId, "CONFIRM_TARGET", "자동 중단 대상이 아닙니다(접속·연장·심사 등)", actorId = null)
        }
    }

    @Nested
    inner class Retry {
        @Test
        fun `실행 정지가 실패하면 작업을 열어 둔 채 기다리고 새 리더가 이어서 마친다`() {
            val appId = insertApp(type = "FE_BE_DB", prod = true)
            failing += "execution PROD false"
            stop(appId)
            assertEquals(Operation.STOP, lifecycleStateRepository.findRunningOperation(appId)?.operation)
            assertEquals(AppStatus.OPERATING, status(appId))

            failing.clear()
            executor().poll()

            assertEquals(listOf("execution PROD false"), calls)
            assertEquals(AppStatus.STOPPED, status(appId))
            assertEquals(Event("STOPPED", adminId), lastEvent(appId))
        }

        @Test
        fun `실행 정지를 요청한 뒤 다시 실행하면 대상 재확인을 건너뛰고 실패로 닫지 않는다`() {
            val appId = autoStopTarget()
            failing += "execution PROD false"
            stop(appId, actorId = null)
            assertEquals(Operation.STOP, lifecycleStateRepository.findRunningOperation(appId)?.operation)

            // 실행 정지 요청 뒤 집계된 접속으로 자동 중단 대상에서 빠져도, 이미 멈춘 앱의 주소를 다시 열지 않는다.
            jdbcTemplate.update(
                "INSERT INTO app_daily_access(app_id,env,member_id,access_date,last_accessed_at) VALUES (?,'PROD',?,?,?)",
                appId,
                ownerId,
                LocalDate.now(clock),
                OffsetDateTime.now(clock),
            )
            failing.clear()
            executor().poll()

            assertEquals(AppStatus.STOPPED, status(appId))
            assertEquals(Event("STOPPED", null), lastEvent(appId))
            assertEquals(
                1,
                jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM lifecycle_event WHERE app_id = ? AND event_type = 'EXECUTION_STOPPED'",
                    Int::class.java,
                    appId,
                ),
            )
        }
    }

    /** 중지 결과 알림(9.3.6 9단계, 9.3.7, 9.3.11). 알림은 결과 기록과 같은 트랜잭션에 남습니다. */
    @Nested
    inner class Notify {
        @Test
        fun `수동 중지가 끝나면 담당자에게만 관리자·사유·폐기 예정일과 고쳐서 다시 배포하는 할 일을 알린다`() {
            val appId = insertApp(prod = true)

            stop(appId)

            assertEquals(
                listOf(
                    Notice(
                        ownerId,
                        "[중단] app-1",
                        "관리자가 중단했습니다.\n사유: 미사용\n2027-01-18에 삭제됩니다.\n" +
                            "다시 쓰려면 문제를 고쳐 확인용 배포를 한 뒤 공개 요청을 올리세요.",
                    ),
                ),
                notices(),
            )
        }

        @Test
        fun `담당자가 운영을 중지하면 담당자에게만 사유·폐기 예정일과 다시 공개 요청하는 할 일을 알린다`() {
            val appId = insertApp(prod = true)

            stop(appId, actorId = ownerId)

            assertEquals(
                listOf(
                    Notice(
                        ownerId,
                        "[중단] app-1",
                        "운영을 중지했습니다.\n사유: 미사용\n2027-01-18에 삭제됩니다.\n" +
                            "다시 쓰려면 확인용 배포를 한 뒤 공개 요청을 올리세요.",
                    ),
                ),
                notices(),
            )
        }

        @Test
        fun `자동 중지가 끝나면 담당자에게만 무응답 중지와 공개 요청으로 다시 쓰는 방법을 알린다`() {
            autoStopTarget()

            stop(1, actorId = null)

            assertEquals(listOf(ownerId), notices().map { it.recipientId })
            assertTrue(notices().all { it.title == "[중단] app-1" && it.content.contains("오래 쓰지 않아 중단했습니다.") })
            assertTrue(notices().single().content.contains("확인용 배포를 한 뒤 공개 요청을 올리세요. 코드는 고치지 않아도 됩니다."))
        }

        @Test
        fun `중지가 실패하면 관리자에게만 실패 단계와 원인을 알린다`() {
            val appId = insertApp(prod = true)
            insertPendingReview(appId)
            failing += "cancel"

            stop(appId)

            assertEquals(
                listOf(Notice(adminId, "[중단 실패] app-1", "실패 단계: 심사 취소\n원인: 배포 플랫폼에 심사 취소를 요청하지 못했습니다")),
                notices(),
            )
            // 중단한 관리자가 화면에서 실패를 보므로 Teams·메일로는 보내지 않는다(S15P31A406-444).
            assertEquals(0, applicationEvents.stream(NotificationSentEvent::class.java).count())
        }

        @Test
        fun `같은 알림에 대한 자동 중지가 세 번째 실패하면 수동 조치 필요로 알린다`() {
            val appId = autoStopTarget()
            repeat(2) {
                insertEvent(appId, "STOP_STARTED")
                insertEvent(appId, "STOP_FAILED")
            }
            // 남아 있던 승인 대기 요청의 취소에서 실패시킨다. 가장 최근 요청은 승인됐으므로 심사 중이 아니라 자동 중지 대상은 그대로다.
            insertPendingReview(appId)
            jdbcTemplate.update(
                "INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status, closed_at, created_at) " +
                    "VALUES (?, ?, 'img', '변경', 'APPROVED', '2026-10-12 12:00+09', '2026-10-12 12:00+09')",
                appId,
                ownerId,
            )
            jdbcTemplate.update("UPDATE publish_request SET created_at='2026-10-11 12:00+09' WHERE app_id=? AND status='PENDING'", appId)
            failing += "cancel"

            stop(appId, actorId = null)

            val notice = notices().single()
            assertEquals("[중단 실패] app-1 — 수동 조치 필요", notice.title)
            assertTrue(notice.content.startsWith("자동 중단이 3번 실패해 멈췄습니다. 직접 중단하거나 사용 기간을 연장하세요.\n실패 단계: "))
            // 사람이 손대야 풀리므로 관리자 Teams에 보낸다(S15P31A406-444).
            assertEquals(
                listOf(setOf(TeamsWorkflowChannel.NAME)),
                applicationEvents.stream(NotificationSentEvent::class.java).map { it.channels }.toList(),
            )
        }

        @Test
        fun `실행 정지를 재시도하는 동안에는 알리지 않는다`() {
            val appId = insertApp(prod = true)
            failing += "execution PROD false"

            stop(appId)

            assertEquals(emptyList<Notice>(), notices())
        }
    }

    /** 배포 플랫폼 가짜. 호출을 "종류 대상 값" 문자열로 [calls]에 남긴다. */
    private inner class RecordingDeployment : DeploymentRuntimeClient {
        /** 실패시킬 때만 남긴다. 성공한 사전 점검은 기존 호출 순서 검증을 바꾸지 않는다. */
        override fun precheckStop(
            projectId: Long,
            operationId: Long,
        ) {
            if ("precheck rejected" in failing) throw DeploymentRejectedException(PRECHECK_REJECTED)
            if ("precheck" in failing) error("precheck 실패")
        }

        override fun quiesceApp(
            projectId: Long,
            operationId: Long,
        ) {
            if (appRuntimeRepository.hasAppDatabase(projectId)) record("quiesce")
        }

        override fun deleteAppDatabases(
            projectId: Long,
            backupKey: String?,
            operationId: Long,
        ) {
            if (backupKey == null && !appRuntimeRepository.hasAppDatabase(projectId)) return
            assertTrue(backupKey in snapshots.values)
            record("delete DB")
            jdbcTemplate.update("UPDATE app_database SET status = 'DROPPED', dropped_at = now() WHERE app_id = ?", projectId)
            if (failAfterDrop) {
                failAfterDrop = false
                error("삭제 응답 유실")
            }
        }

        override fun cancelReview(
            projectId: Long,
            reason: String,
            actorId: Long?,
        ) = record("cancel $reason by $actorId")

        override fun setExecution(
            projectId: Long,
            env: AppEnv,
            running: Boolean,
        ) = record("execution $env $running")

        override fun deleteResources(projectId: Long) = record("delete")

        override fun deleteDataVolume(projectId: Long) = error("중지는 데이터 볼륨을 지우지 않습니다")

        override fun deleteConfig(projectId: Long) = error("중지는 앱 설정을 지우지 않습니다")

        override fun checkRestart(projectId: Long) = error("중지는 재시작 전 점검을 하지 않습니다")

        override fun startupFailure(
            projectId: Long,
            env: AppEnv,
            since: OffsetDateTime,
        ) = error("중지는 기동을 기다리지 않습니다")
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

    private fun databaseApp(): Long {
        val appId = insertApp(type = "FE_BE", prod = true)
        jdbcTemplate.update("INSERT INTO app_database(app_id,env,status) VALUES (?,'PROD','ACTIVE')", appId)
        return appId
    }

    private fun executor() =
        OperationExecutor(
            { true },
            lifecycleStateRepository,
            operationResultRecorder,
            listOf(
                StopProcedure(
                    deployment,
                    appRuntimeRepository,
                    lifecycleStateService,
                    notificationSender,
                    entityManager,
                    clock,
                    backup,
                    progress,
                    appHealthService,
                ),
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
            "INSERT INTO member (name, sso_subject, email, role) VALUES (?, ?, ?, ?::member_role) RETURNING member_id",
            name,
            "sso-$name",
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

    private fun insertPromotingReview(appId: Long) {
        jdbcTemplate.update(
            "INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status, closed_at, promotion_step, " +
                "promotion_step_at) VALUES (?, ?, 'img', '변경', 'PROMOTING', now(), 'CLONE', now())",
            appId,
            ownerId,
        )
    }

    /** 2026년 KST 오전 10시. */
    private fun kst(
        month: Int,
        day: Int,
    ): OffsetDateTime = OffsetDateTime.of(2026, month, day, 10, 0, 0, 0, ZoneOffset.ofHours(9))

    private companion object {
        const val PRECHECK_REJECTED = "공개 주소가 공개 DB가 아닌 다른 DB를 써서 중단 백업이 실제 데이터를 담지 못합니다."
    }
}
