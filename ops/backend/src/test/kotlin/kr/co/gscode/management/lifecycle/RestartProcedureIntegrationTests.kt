package kr.co.gscode.management.lifecycle

import jakarta.persistence.EntityManager
import kr.co.gscode.management.OpsIntegrationTest
import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.health.service.AppHealthService
import kr.co.gscode.management.lifecycle.backup.AppBackup
import kr.co.gscode.management.lifecycle.backup.FakeAppBackup
import kr.co.gscode.management.lifecycle.client.DeploymentRuntimeClient
import kr.co.gscode.management.lifecycle.domain.BackupTarget
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.repository.AppRuntimeRepository
import kr.co.gscode.management.lifecycle.repository.LifecycleStateRepository
import kr.co.gscode.management.lifecycle.service.ExecutionProgress
import kr.co.gscode.management.lifecycle.service.LifecycleEventRecorder
import kr.co.gscode.management.lifecycle.service.OperationExecutor
import kr.co.gscode.management.lifecycle.service.OperationResultRecorder
import kr.co.gscode.management.lifecycle.service.OperationStarter
import kr.co.gscode.management.lifecycle.service.RestartProcedure
import kr.co.gscode.management.lifecycle.service.RestoredBackupCleanup
import kr.co.gscode.management.lifecycle.service.StartResult
import kr.co.gscode.management.lifecycle.service.StartupCheck
import kr.co.gscode.management.notification.service.NotificationSender
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 재시작 절차(기능 명세서 9.3.10)를 실제 PostgreSQL과 가짜 배포 플랫폼으로 검증합니다.
 * 헬스체크 결과는 `app_health`에 직접 넣고, 시계는 시작 기록(DB 시각)과 같은 지금에서 시작해 테스트가 앞으로 돌립니다.
 * 실행기는 테스트마다 하나 만들어 재시도 대기를 기억하게 하고, 동기로 실행합니다.
 */
class RestartProcedureIntegrationTests : OpsIntegrationTest() {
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

    @Autowired
    lateinit var jdbcClient: JdbcClient

    @Autowired lateinit var progress: ExecutionProgress

    @Autowired lateinit var events: LifecycleEventRecorder

    @Autowired lateinit var transactionManager: PlatformTransactionManager

    private val clock = MutableClock(Instant.now())

    /** 배포 플랫폼 가짜가 받은 호출을 순서대로 남긴다. */
    private val calls = mutableListOf<String>()

    /** 이 문자열로 시작하는 호출은 실패시킨다(예: "execution PROD true"). */
    private val failing = mutableSetOf<String>()
    private val backup =
        object : AppBackup by FakeAppBackup(clock) {
            override fun restore(
                appId: Long,
                key: String,
                target: BackupTarget,
            ) {
                if ("restore pending" in failing) {
                    throw kr.co.gscode.management.lifecycle.client
                        .DeploymentPendingException("잠금 대기")
                }
                record("restore DB")
            }

            override fun deleteRestored(
                appId: Long,
                key: String,
            ) = record("delete backup")
        }

    /** 배포 플랫폼이 알려 줄 환경별 기동 실패 원인이다. */
    private val startupFailures = mutableMapOf<AppEnv, String>()
    private lateinit var executor: OperationExecutor
    private var adminId = 0L
    private var ownerId = 0L
    private var templateId = 0L
    private var appSeq = 0

    @BeforeEach
    fun setUp() {
        jdbcTemplate.execute(
            "TRUNCATE lifecycle_event, app_health, notification, publish_request_access_member, publish_request_access_department, " +
                "publish_request_data_source, publish_request, app_data_source, " +
                "data_source, app, template, member RESTART IDENTITY CASCADE",
        )
        adminId = insertMember("ADMIN", "admin")
        ownerId = insertMember("DEVELOPER", "owner")
        templateId =
            insertReturningId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
        executor = newExecutor()
    }

    /** 새 실행기와 절차. 리더가 바뀐 것처럼 재시도 대기와 절차의 메모리를 비우고 처음 단계부터 다시 실행한다. */
    private fun newExecutor() =
        OperationExecutor(
            { true },
            lifecycleStateRepository,
            operationResultRecorder,
            listOf(
                RestartProcedure(
                    RecordingDeployment(),
                    StartupCheck(appHealthService, RecordingDeployment(), clock),
                    appRuntimeRepository,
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

    @Test
    fun `일시적인 DB 복원 잠금 충돌은 작업을 닫거나 실행을 재개하지 않는다`() {
        val id = stoppedDatabaseApp()
        failing += "restore pending"
        restart(id)
        assertTrue(lifecycleStateRepository.findRunningOperation(id) != null)
        assertTrue(calls.none { it.startsWith("execution") })
        failing.clear()
        pollAfter(Duration.ofMinutes(2))
        assertTrue(calls.any { it.startsWith("execution") })
    }

    @Test
    fun `실행을 재개해 기동을 기다리는 동안에도 승인된 데이터 권한은 이미 부여되어 있다`() {
        val id = insertApp(prod = true)
        restart(id)
        assertTrue(hasGrantedAccess(id))
        assertTrue(lifecycleStateRepository.findRunningOperation(id) != null)
    }

    @Test
    fun `공개 승인으로 운영에 복귀한 앱도 성공 뒤 중단 백업을 지운다`() {
        val id = stoppedDatabaseApp()
        jdbcTemplate.update("UPDATE app SET status='OPERATING' WHERE app_id=?", id)
        jdbcTemplate.update(
            "INSERT INTO publish_request(app_id,requester_id,image_name,change_log,status,closed_at) VALUES (?,?,'image','test','APPROVED',now()+interval '1 second')",
            id,
            ownerId,
        )
        cleanup().cleanup()
        cleanup().cleanup()
        assertEquals(1, calls.count { it == "delete backup" })
        assertEquals(
            1,
            jdbcTemplate.queryForObject(
                "SELECT count(*) FROM lifecycle_event WHERE app_id=? AND event_type='BACKUP_DELETED'",
                Int::class.java,
                id,
            ),
        )
    }

    @Nested
    inner class Succeed {
        @Test
        fun `DB 복원 때문에 작업 시작이 오래됐어도 실행을 켠 뒤에는 새 기동 유예를 준다`() {
            val appId = stoppedDatabaseApp()
            jdbcTemplate.update(
                "INSERT INTO lifecycle_event(app_id,event_type,actor_id,created_at) VALUES (?,'RESTART_STARTED',?,now()-interval '10 minutes')",
                appId,
                adminId,
            )
            executor.poll()
            assertEquals(Operation.RESTART, lifecycleStateRepository.findRunningOperation(appId)?.operation)
            assertEquals(listOf("restore DB", "execution PROD true"), calls)
            setHealth(appId, AppEnv.PROD, "HEALTHY")
            pollAfter(Duration.ofSeconds(30))
            assertEquals(AppStatus.OPERATING, status(appId))
        }

        @Test
        fun `같은 작업을 다시 실행해도 최초 실행 재개 기록과 기동 기한을 늘리지 않는다`() {
            val appId = insertApp(prod = true)
            restart(appId)
            val operation = checkNotNull(lifecycleStateRepository.findRunningOperation(appId))
            val started = progress.findStarted(operation)
            assertEquals(started, progress.markStarted(operation))
            assertEquals(
                1,
                jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM lifecycle_event WHERE app_id = ? AND event_type = 'EXECUTION_RESUMED'",
                    Int::class.java,
                    appId,
                ),
            )
        }

        @Test
        fun `DB를 먼저 복구하고 정상 기동과 성공 커밋 뒤에만 중단 백업을 지운다`() {
            val appId = stoppedDatabaseApp()
            restart(appId)
            cleanup().cleanup()
            assertEquals(listOf("restore DB", "execution PROD true"), calls)
            setHealth(appId, AppEnv.PROD, "HEALTHY")
            pollAfter(Duration.ofSeconds(30))
            assertEquals(AppStatus.OPERATING, status(appId))
            cleanup().cleanup()
            cleanup().cleanup()
            assertEquals(1, calls.count { it == "delete backup" })
            assertEquals(
                1,
                jdbcTemplate.queryForObject("SELECT count(*) FROM lifecycle_event WHERE event_type = 'BACKUP_DELETED'", Int::class.java),
            )
        }

        @Test
        fun `S3 백업 삭제가 실패해도 복구는 유지하고 다음 주기에 다시 삭제한다`() {
            val appId = stoppedDatabaseApp()
            restart(appId)
            setHealth(appId, AppEnv.PROD, "HEALTHY")
            pollAfter(Duration.ofSeconds(30))
            failing += "delete backup"
            cleanup().cleanup()
            assertEquals(AppStatus.OPERATING, status(appId))
            assertEquals(
                0,
                jdbcTemplate.queryForObject("SELECT count(*) FROM lifecycle_event WHERE event_type = 'BACKUP_DELETED'", Int::class.java),
            )
            failing.clear()
            cleanup().cleanup()
            assertEquals(1, calls.count { it == "delete backup" })
        }

        @Test
        fun `공개 승인을 반영하는 중이면 재시작을 시작하지 않는다`() {
            val appId = stoppedDatabaseApp()
            insertPromoting(appId)
            assertEquals(StartResult.Promoting, operationStarter.start(appId, Operation.RESTART, adminId, null))
            assertNull(lifecycleStateRepository.findRunningOperation(appId))
        }

        @Test
        fun `시작한 뒤 공개 승인 전환이 보이면 DB 복원과 실행 재개 없이 실패로 닫는다`() {
            val appId = stoppedDatabaseApp()
            operationStarter.start(appId, Operation.RESTART, adminId, null)
            insertPromoting(appId)
            executor.poll()
            cleanup().cleanup()
            assertEquals(emptyList(), calls)
            assertFailed(appId, "CHECK_PROMOTION", "공개 승인한 앱 DB를 전환하는 중이라 재시작할 수 없습니다. 전환이 끝난 뒤 앱 상태를 확인하세요")
        }

        @Test
        fun `DB 복구 실패는 Pod 실행이나 백업 삭제 없이 중단 상태로 남긴다`() {
            val appId = stoppedDatabaseApp()
            failing += "restore DB"
            restart(appId)
            cleanup().cleanup()
            assertEquals(emptyList(), calls)
            assertFailed(appId, "RESTORE_DATA", "앱 DB를 복구하지 못했습니다")
        }

        @Test
        fun `실행 재개 뒤 리더가 바뀌어 다시 한 DB 복구가 실패하면 실행을 다시 멈춘다`() {
            val appId = stoppedDatabaseApp()
            // 실행 재개까지 끝난 재시작을 새 리더가 처음 단계부터 다시 실행한다.
            jdbcTemplate.update("INSERT INTO lifecycle_event(app_id,event_type,actor_id) VALUES (?,'RESTART_STARTED',?)", appId, adminId)
            insertExecutionMarker(appId)
            failing += "restore DB"

            executor.poll()

            assertEquals(listOf("execution PROD false"), calls)
            assertFailed(appId, "RESTORE_DATA", "앱 DB를 복구하지 못했습니다")
        }

        @Test
        fun `실행을 재개하고 기준 환경이 정상이 되면 권한을 다시 부여해 OPERATING이 된다`() {
            val appId = insertApp(dev = true, prod = true)

            restart(appId)
            assertEquals(listOf("execution DEV true", "execution PROD true"), calls)
            assertEquals(AppStatus.STOPPED, status(appId))

            // 기준이 아닌 DEV가 장애여도 기준 환경(PROD)이 정상이면 성공이다.
            setHealth(appId, AppEnv.DEV, "UNHEALTHY")
            setHealth(appId, AppEnv.PROD, "HEALTHY")
            pollAfter(Duration.ofSeconds(20))

            assertEquals(listOf("execution DEV true", "execution PROD true"), calls)
            assertEquals(AppStatus.OPERATING, status(appId))
            assertTrue(hasGrantedAccess(appId))
            assertEquals(LocalDate.now(clock).plusDays(30), expiresOn(appId))
            assertEquals(Event("RESTARTED", adminId), lastEvent(appId))
        }

        @Test
        fun `운영 배포가 없으면 DEV로 기동을 확인하고 DEVELOPING이 된다`() {
            val appId = insertApp(dev = true)

            restart(appId)
            setHealth(appId, AppEnv.DEV, "HEALTHY")
            pollAfter(Duration.ofSeconds(20))

            assertEquals(AppStatus.DEVELOPING, status(appId))
        }

        @Test
        fun `중지 전의 정상 기록이 남아 있어도 기동 중으로 바꾼 뒤 다시 확인한다`() {
            val appId = insertApp(prod = true)
            jdbcTemplate.update("INSERT INTO app_health (app_id, env, health) VALUES (?, 'PROD', 'HEALTHY')", appId)

            restart(appId)

            assertEquals(listOf("execution PROD true"), calls)
            assertEquals(Operation.RESTART, lifecycleStateRepository.findRunningOperation(appId)?.operation)
        }

        @Test
        fun `정적 앱은 실행 재개와 기동 확인 없이 바로 가동 상태가 된다`() {
            val appId = insertApp(type = "STATIC_WEBSITE", prod = true)

            restart(appId)

            assertEquals(emptyList<String>(), calls)
            assertEquals(AppStatus.OPERATING, status(appId))
        }

        @Test
        fun `헬스체크하지 않는 FE_ONLY는 실행을 재개하고 기동 확인 없이 마친다`() {
            val appId = insertApp(type = "FE_ONLY", prod = true)

            restart(appId)

            assertEquals(listOf("execution PROD true"), calls)
            assertEquals(AppStatus.OPERATING, status(appId))
            assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM app_health", Int::class.java))
        }

        @Test
        fun `배포가 없는 앱은 런타임 제어 없이 DEVELOPING이 되고, 공개 승인 전이라 권한을 부여하지 않는다`() {
            val appId = insertApp(approved = false)

            restart(appId)

            assertEquals(emptyList<String>(), calls)
            assertEquals(AppStatus.DEVELOPING, status(appId))
            assertFalse(hasGrantedAccess(appId))
        }

        @Test
        fun `가장 최근 승인된 공개 요청의 데이터 소스만 다시 부여하고 등록만 한 데이터 소스는 두지 않는다`() {
            val appId = insertApp(type = "STATIC_WEBSITE", prod = true)
            val unapproved = insertDataSource(appId)

            restart(appId)

            assertEquals(AppStatus.OPERATING, status(appId))
            assertEquals(1, grantedCount(appId))
            assertNull(
                jdbcTemplate.queryForObject(
                    "SELECT granted_at FROM app_data_source WHERE app_id = ? AND data_source_id = ?",
                    java.time.OffsetDateTime::class.java,
                    appId,
                    unapproved,
                ),
            )
        }
    }

    /** 리더가 바뀌어 처음 단계부터 다시 실행할 때(0.7 정합화) */
    @Nested
    inner class Rerun {
        @Test
        fun `기한이 지났어도 이번 작업에서 이미 정상이 된 환경은 기동 중으로 되돌리지 않고 마친다`() {
            val appId = insertApp(prod = true)
            // 10분 전에 시작한 재시작이 기동을 확인하고 권한 재부여를 재시도하던 중 리더가 바뀌었다.
            jdbcTemplate.update(
                "INSERT INTO lifecycle_event (app_id, event_type, actor_id, created_at) VALUES (?, 'RESTART_STARTED', ?, now() - interval '10 minutes')",
                appId,
                adminId,
            )
            insertExecutionMarker(appId)
            jdbcTemplate.update(
                "INSERT INTO app_health (app_id, env, health, changed_at) VALUES (?, 'PROD', 'HEALTHY', now() - interval '3 minutes')",
                appId,
            )

            executor.poll()

            assertEquals(listOf("execution PROD true"), calls)
            assertEquals(AppStatus.OPERATING, status(appId))
            assertEquals(Event("RESTARTED", adminId), lastEvent(appId))
        }
    }

    /** 실패하면 어느 단계든 실행 정지·권한 회수로 되돌려 STOPPED를 유지한다. 실패 설명은 단계별 고정 문구다. */
    @Nested
    inner class Fail {
        @Test
        fun `일부 환경만 실행이 재개되고 실패하면 모두 되돌린다`() {
            val appId = insertApp(dev = true, prod = true)
            failing += "execution PROD true"

            restart(appId)

            assertEquals(
                listOf("execution DEV true", "execution DEV false", "execution PROD false"),
                calls,
            )
            assertFailed(appId, "RESUME_EXECUTION", "배포 플랫폼에 실행 재개를 요청하지 못했습니다")
        }

        @Test
        fun `배포 플랫폼이 기동 실패를 알려 주면 기한을 기다리지 않고 실행을 다시 멈춘다`() {
            val appId = insertApp(dev = true, prod = true)

            restart(appId)
            startupFailures[AppEnv.DEV] = "앱 DB 마이그레이션 Job이 실패했습니다(종료 코드 1)."
            pollAfter(Duration.ofSeconds(20))

            assertEquals(
                listOf("execution DEV true", "execution PROD true", "execution DEV false", "execution PROD false"),
                calls,
            )
            assertFailed(appId, "STARTUP_TIMEOUT", "DEV 환경의 기동이 실패했습니다: 앱 DB 마이그레이션 Job이 실패했습니다(종료 코드 1).")
        }

        @Test
        fun `기동하지 못해 실행을 다시 멈추려다 실패하면 실패로 닫지 않고 멈출 때까지 다시 시도한다`() {
            val appId = insertApp(prod = true)

            restart(appId)
            setHealth(appId, AppEnv.PROD, "UNHEALTHY")
            failing += "execution PROD false"
            pollAfter(Duration.ofSeconds(20))

            // 실행이 켜진 채 중단 상태로 닫지 않는다.
            assertEquals(listOf("execution PROD true"), calls)
            assertEquals(Operation.RESTART, lifecycleStateRepository.findRunningOperation(appId)?.operation)

            failing.clear()
            pollAfter(Duration.ofMinutes(2))

            assertEquals(listOf("execution PROD true", "execution PROD false"), calls)
            assertFailed(appId, "STARTUP_TIMEOUT", "기동 유예 5분 안에 PROD 환경이 정상이 되지 않았습니다")
        }

        @Test
        fun `실행을 다시 멈추는 중에 늦게 정상이 된 헬스로 성공 처리하지 않고 되돌리기를 마친다`() {
            val appId = insertApp(dev = true, prod = true)
            restart(appId)
            setHealth(appId, AppEnv.PROD, "UNHEALTHY")
            failing += "execution DEV false"
            pollAfter(Duration.ofSeconds(20))
            assertEquals(Operation.RESTART, lifecycleStateRepository.findRunningOperation(appId)?.operation)

            // PROD는 정지를 요청했지만 늦게 도착한 정상 응답이 남아 있다.
            setHealth(appId, AppEnv.PROD, "HEALTHY")
            failing.clear()
            pollAfter(Duration.ofMinutes(2))

            assertEquals(
                listOf("execution DEV true", "execution PROD true", "execution PROD false", "execution DEV false", "execution PROD false"),
                calls,
            )
            assertFailed(appId, "STARTUP_TIMEOUT", "기동 유예 5분 안에 PROD 환경이 정상이 되지 않았습니다")
        }

        @Test
        fun `실행을 다시 멈추는 중에 리더가 바뀌어도 실행을 다시 켜지 않고 되돌리기를 마친다`() {
            val appId = insertApp(dev = true, prod = true)
            restart(appId)
            setHealth(appId, AppEnv.PROD, "UNHEALTHY")
            failing += "execution DEV false"
            pollAfter(Duration.ofSeconds(20))
            failing.clear()

            // 새 리더는 처음 단계부터 다시 실행한다.
            newExecutor().poll()

            assertEquals(
                listOf("execution DEV true", "execution PROD true", "execution PROD false", "execution DEV false", "execution PROD false"),
                calls,
            )
            assertFailed(appId, "STARTUP_TIMEOUT", "재시작에 실패해 실행을 다시 멈추던 중이었습니다")
        }

        @Test
        fun `기준 환경이 장애가 되면 실행을 다시 멈춘다`() {
            val appId = insertApp(prod = true)

            restart(appId)
            setHealth(appId, AppEnv.PROD, "UNHEALTHY")
            pollAfter(Duration.ofSeconds(20))

            assertEquals(listOf("execution PROD true", "execution PROD false"), calls)
            assertFailed(appId, "STARTUP_TIMEOUT", "기동 유예 5분 안에 PROD 환경이 정상이 되지 않았습니다")
            assertNull(appHealthService.healthOf(appId, AppEnv.PROD))
            appHealthService.record(
                kr.co.gscode.management.health.domain
                    .HealthCheckTarget(appId, AppEnv.PROD, "app-1"),
                "https://example.invalid",
                true,
                java.time.OffsetDateTime.now(clock),
            )
            assertNull(appHealthService.healthOf(appId, AppEnv.PROD))
        }

        @Test
        fun `권한 재부여 뒤 처음 단계부터 다시 실행해 기한을 넘기면 권한까지 되돌린다`() {
            val appId = insertApp(prod = true)
            // 권한 재부여까지 끝난 재시작이 10분 전에 시작됐고, 리더가 바뀌어 처음 단계부터 다시 실행한다.
            jdbcTemplate.update(
                "INSERT INTO lifecycle_event (app_id, event_type, actor_id, created_at) VALUES (?, 'RESTART_STARTED', ?, now() - interval '10 minutes')",
                appId,
                adminId,
            )
            insertExecutionMarker(appId)
            jdbcTemplate.update("UPDATE app_data_source SET granted_at = now() WHERE app_id = ?", appId)

            executor.poll()

            assertEquals(listOf("execution PROD true", "execution PROD false"), calls)
            assertFailed(appId, "STARTUP_TIMEOUT", "기동 유예 5분 안에 PROD 환경이 정상이 되지 않았습니다")
            assertNull(appHealthService.healthOf(appId, AppEnv.PROD))
            appHealthService.record(
                kr.co.gscode.management.health.domain
                    .HealthCheckTarget(appId, AppEnv.PROD, "app-1"),
                "https://example.invalid",
                true,
                java.time.OffsetDateTime.now(clock),
            )
            assertNull(appHealthService.healthOf(appId, AppEnv.PROD))
            assertFalse(hasGrantedAccess(appId))
        }

        @Test
        fun `시작 기록부터 5분 30초가 지나도 기동 중이면 실패로 닫는다`() {
            val appId = insertApp(prod = true)

            restart(appId)
            pollAfter(Duration.ofMinutes(5))
            assertEquals(Operation.RESTART, lifecycleStateRepository.findRunningOperation(appId)?.operation)
            pollAfter(Duration.ofSeconds(40))

            assertFailed(appId, "STARTUP_TIMEOUT", "기동 유예 5분 안에 PROD 환경이 정상이 되지 않았습니다")
            assertNull(appHealthService.healthOf(appId, AppEnv.PROD))
            appHealthService.record(
                kr.co.gscode.management.health.domain
                    .HealthCheckTarget(appId, AppEnv.PROD, "app-1"),
                "https://example.invalid",
                true,
                java.time.OffsetDateTime.now(clock),
            )
            assertNull(appHealthService.healthOf(appId, AppEnv.PROD))
        }

        @Test
        fun `실패 처리 중 권한 회수가 실패해도 단계를 다시 실행하지 않고 실패 기록만 다시 남긴다`() {
            val appId = insertApp(prod = true)
            var revokeFailures = 1
            val flakyRepository =
                object : AppRuntimeRepository(jdbcClient) {
                    override fun revokeDataAccess(appId: Long) {
                        if (revokeFailures-- > 0) error("DB 연결 끊김")
                        super.revokeDataAccess(appId)
                    }
                }
            val flakyExecutor =
                OperationExecutor(
                    { true },
                    lifecycleStateRepository,
                    operationResultRecorder,
                    listOf(
                        RestartProcedure(
                            RecordingDeployment(),
                            StartupCheck(appHealthService, RecordingDeployment(), clock),
                            flakyRepository,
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
            operationStarter.start(appId, Operation.RESTART, adminId, null)
            flakyExecutor.poll()
            setHealth(appId, AppEnv.PROD, "UNHEALTHY")
            clock.now = clock.now.plusSeconds(20)
            flakyExecutor.poll()
            assertEquals(Operation.RESTART, lifecycleStateRepository.findRunningOperation(appId)?.operation)

            clock.now = clock.now.plus(Duration.ofMinutes(1))
            flakyExecutor.poll()

            assertEquals(listOf("execution PROD true", "execution PROD false"), calls)
            assertFailed(appId, "STARTUP_TIMEOUT", "기동 유예 5분 안에 PROD 환경이 정상이 되지 않았습니다")
            assertNull(appHealthService.healthOf(appId, AppEnv.PROD))
            appHealthService.record(
                kr.co.gscode.management.health.domain
                    .HealthCheckTarget(appId, AppEnv.PROD, "app-1"),
                "https://example.invalid",
                true,
                java.time.OffsetDateTime.now(clock),
            )
            assertNull(appHealthService.healthOf(appId, AppEnv.PROD))
            assertFalse(hasGrantedAccess(appId))
        }
    }

    /** 재시작 결과 알림(9.3.10, 9.4.1). 성공은 담당자가, 실패는 담당자와 관리자가 플랫폼 알림으로 받는다(S15P31A406-444). */
    @Nested
    inner class Notify {
        @Test
        fun `재시작이 끝나면 담당자에게만 다시 쓸 수 있다는 것과 사용 기한을 알린다`() {
            val appId = insertApp(type = "STATIC_WEBSITE", prod = true)

            restart(appId)

            assertEquals(listOf(ownerId), notices().map { it.recipientId })
            assertEquals(
                "관리자가 앱을 다시 열었습니다. 지금부터 쓸 수 있습니다.\n사용 기한: ${LocalDate.now(clock).plusDays(30)}",
                notices().first().content,
            )
            assertTrue(notices().all { it.title == "[재시작] app-1" })
        }

        @Test
        fun `재시작이 실패하면 담당자와 관리자에게 결과와 원인을 알린다`() {
            val appId = insertApp(prod = true)
            failing += "execution PROD true"

            restart(appId)

            assertEquals(listOf(adminId, ownerId), notices().map { it.recipientId }.sorted())
            assertTrue(
                notices().all {
                    it.title == "[재시작 실패] app-1" &&
                        it.content == "앱을 다시 열지 못해 중단 상태로 남았습니다.\n원인: 배포 플랫폼에 실행 재개를 요청하지 못했습니다 (실행 재개)"
                },
            )
        }

        @Test
        fun `기동을 기다리는 동안에는 알리지 않는다`() {
            val appId = insertApp(prod = true)

            restart(appId)

            assertEquals(emptyList<Notice>(), notices())
        }
    }

    /** 배포 플랫폼 가짜. 호출을 "종류 환경 값" 문자열로 [calls]에 남긴다. 재시작은 심사 취소를 쓰지 않는다. */
    private inner class RecordingDeployment : DeploymentRuntimeClient {
        override fun cancelReview(
            projectId: Long,
            reason: String,
            actorId: Long?,
        ) = error("재시작은 심사 취소를 요청하지 않습니다")

        override fun setExecution(
            projectId: Long,
            env: AppEnv,
            running: Boolean,
        ) {
            if (running && grantedCount(projectId) > 0) assertTrue(hasGrantedAccess(projectId))
            record("execution $env $running")
        }

        override fun deleteResources(projectId: Long) = record("delete")

        override fun deleteDataVolume(projectId: Long) = error("재시작은 데이터 볼륨을 지우지 않습니다")

        override fun deleteConfig(projectId: Long) = error("재시작은 앱 설정을 지우지 않습니다")

        override fun checkRestart(projectId: Long) = error("재시작 전 점검은 시작 API(LifecycleActionService)가 합니다")

        override fun startupFailure(
            projectId: Long,
            env: AppEnv,
            since: OffsetDateTime,
        ): String? = startupFailures[env]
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

    /** 관리자가 재시작을 시작하고 실행기를 한 번 돌린다. */
    private fun insertExecutionMarker(appId: Long) {
        jdbcTemplate.update(
            "INSERT INTO lifecycle_event(app_id,event_type,detail,created_at) " +
                "SELECT app_id,'EXECUTION_RESUMED','작업 #' || lifecycle_event_id,now()-interval '9 minutes' " +
                "FROM lifecycle_event WHERE app_id = ? AND event_type = 'RESTART_STARTED' ORDER BY lifecycle_event_id DESC LIMIT 1",
            appId,
        )
    }

    private fun stoppedDatabaseApp(): Long {
        val id = insertApp(prod = true)
        jdbcTemplate.update("INSERT INTO lifecycle_event(app_id,event_type,backup_key) VALUES (?,'STOPPED',?)", id, "stopped/$id/1.dump")
        return id
    }

    @Test
    fun `이전 중단 백업이나 이미 복구한 백업을 새 앱 DB 백업으로 다시 복원하지 않는다`() {
        val id = insertApp(prod = true)
        jdbcTemplate.update(
            "INSERT INTO lifecycle_event(app_id,event_type,backup_key) VALUES (?,'STOPPED',?)",
            id,
            "backup/$id/legacy.dump",
        )
        assertNull(appRuntimeRepository.findStoppedBackupKey(id))
        jdbcTemplate.update("INSERT INTO lifecycle_event(app_id,event_type,backup_key) VALUES (?,'STOPPED',?)", id, "stopped/$id/2.dump")
        assertEquals("stopped/$id/2.dump", appRuntimeRepository.findStoppedBackupKey(id))
        jdbcTemplate.update(
            "INSERT INTO lifecycle_event(app_id,event_type,backup_key) VALUES (?,'RESTORED',?)",
            id,
            "backup/$id/restored.dump",
        )
        assertNull(appRuntimeRepository.findStoppedBackupKey(id))
    }

    private fun cleanup() = RestoredBackupCleanup({ true }, jdbcClient, backup, events, TransactionTemplate(transactionManager))

    private fun insertPromoting(appId: Long) {
        jdbcTemplate.update(
            "INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status, closed_at, " +
                "promotion_step, promotion_step_at) VALUES (?, ?, 'img', '변경', 'PROMOTING', now(), 'MIGRATE', now())",
            appId,
            ownerId,
        )
    }

    private fun restart(appId: Long) {
        operationStarter.start(appId, Operation.RESTART, adminId, null)
        executor.poll()
        lifecycleStateRepository.findRunningOperation(appId)?.let { operation ->
            progress.findStarted(operation)?.toInstant()?.let { if (clock.now.isBefore(it)) clock.now = it }
        }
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
        assertEquals(Event("RESTART_FAILED", adminId, failedStep, detail), lastEvent(appId))
        assertNull(lifecycleStateRepository.findRunningOperation(appId))
        assertEquals(AppStatus.STOPPED, status(appId))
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
            "INSERT INTO member (name, sso_subject, email, role) VALUES (?, ?, ?, ?::member_role) RETURNING member_id",
            name,
            "sso-$name",
            "$name@example.com",
            role,
        )

    /** 중지된 앱을 만들고, 중지 때 회수된(`granted_at`이 빈) 데이터 권한 하나를 연결한다. [approved]면 그 데이터 소스로 승인된 공개 요청을 남긴다. */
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
                    "VALUES (?, ?::app_type, 'DASHBOARD', ?, ?, 'STOPPED', ?, ?, ?) RETURNING app_id",
                name,
                type,
                ownerId,
                templateId,
                name,
                if (dev) "img:dev" else null,
                if (prod) "img:prod" else null,
            )
        val dataSourceId = insertDataSource(appId)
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

    /** 데이터 소스를 만들어 권한이 없는(`granted_at`이 빈) 상태로 앱에 연결한다. 중지 때 회수됐거나 공개 승인 전인 상태다. */
    private fun insertDataSource(appId: Long): Long {
        val dataSourceId =
            insertReturningId(
                "INSERT INTO data_source (target, permission, display_name) " +
                    "VALUES ('ATHENA_TABLE', ARRAY['READ']::data_source_permission[], ?) RETURNING data_source_id",
                "ATHENA_TABLE-$appId-${System.nanoTime()}",
            )
        jdbcTemplate.update("INSERT INTO app_data_source (app_id, data_source_id, granted_at) VALUES (?, ?, NULL)", appId, dataSourceId)
        return dataSourceId
    }

    private fun grantedCount(appId: Long): Int =
        checkNotNull(
            jdbcTemplate.queryForObject(
                "SELECT count(*) FROM app_data_source WHERE app_id = ? AND granted_at IS NOT NULL",
                Int::class.java,
                appId,
            ),
        )
}
