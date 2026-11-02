package kr.co.gscode.management.lifecycle

import kr.co.gscode.management.OpsIntegrationTest
import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.global.config.OperationTaskExecutorConfig
import kr.co.gscode.management.global.leader.LeaderElection
import kr.co.gscode.management.lifecycle.domain.LifecycleEventType
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.domain.RunningOperation
import kr.co.gscode.management.lifecycle.repository.LifecycleStateRepository
import kr.co.gscode.management.lifecycle.service.Completion
import kr.co.gscode.management.lifecycle.service.OperationExecutor
import kr.co.gscode.management.lifecycle.service.OperationProcedure
import kr.co.gscode.management.lifecycle.service.OperationResultRecorder
import kr.co.gscode.management.lifecycle.service.OperationStarter
import kr.co.gscode.management.lifecycle.service.OperationStep
import kr.co.gscode.management.lifecycle.service.StartResult
import kr.co.gscode.management.lifecycle.service.StepResult
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import org.springframework.test.util.ReflectionTestUtils
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 작업 시작과 실행기(기능 명세서 0.7)를 실제 PostgreSQL과 가짜 절차로 검증합니다. 실행기는 테스트마다 직접 만들어 동기로 실행합니다. */
class OperationIntegrationTests : OpsIntegrationTest() {
    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    lateinit var operationStarter: OperationStarter

    @Autowired
    lateinit var lifecycleStateRepository: LifecycleStateRepository

    @Autowired
    lateinit var operationResultRecorder: OperationResultRecorder

    @Autowired
    lateinit var operationExecutor: OperationExecutor

    @Autowired
    @Qualifier(OperationTaskExecutorConfig.OPERATION_TASK_EXECUTOR)
    lateinit var operationTaskExecutor: ThreadPoolTaskExecutor

    @Autowired
    @Qualifier(TaskExecutionAutoConfiguration.APPLICATION_TASK_EXECUTOR_BEAN_NAME)
    lateinit var applicationTaskExecutor: ThreadPoolTaskExecutor

    private val clock = MutableClock(Instant.parse("2026-10-20T01:00:00Z"))
    private var adminId = 0L
    private var ownerId = 0L
    private var templateId = 0L

    @BeforeEach
    fun setUp() {
        jdbcTemplate.execute("TRUNCATE lifecycle_event, app, template, member RESTART IDENTITY CASCADE")
        adminId = insertMember("ADMIN", "admin")
        ownerId = insertMember("DEVELOPER", "owner")
        templateId =
            insertReturningId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
    }

    @Nested
    inner class Start {
        @Test
        fun `가동 중인 앱의 중지를 시작하면 수행자와 사유를 남기고 진행 중이 된다`() {
            val appId = insertApp(AppStatus.OPERATING)

            val result = operationStarter.start(appId, Operation.STOP, adminId, "사용 부서 요청")

            assertIs<StartResult.Started>(result)
            assertEquals(listOf(Event("STOP_STARTED", adminId, detail = "사용 부서 요청")), events(appId))
            assertEquals(result.eventId, lifecycleStateRepository.findRunningOperation(appId)?.startedEventId)
        }

        @Test
        fun `진행 중인 작업이 있으면 시작하지 않는다`() {
            val appId = insertApp(AppStatus.OPERATING)
            operationStarter.start(appId, Operation.STOP, adminId, "첫 요청")

            assertEquals(StartResult.Busy(Operation.STOP), operationStarter.start(appId, Operation.STOP, adminId, "두 번째 요청"))
        }

        @Test
        fun `전제 상태가 아니면 시작하지 않는다`() {
            val appId = insertApp(AppStatus.OPERATING)

            assertEquals(StartResult.NotStartable(AppStatus.OPERATING), operationStarter.start(appId, Operation.RESTART, adminId, null))
        }

        @Test
        fun `앱이 없으면 NotFound다`() {
            assertEquals(StartResult.NotFound, operationStarter.start(999, Operation.STOP, adminId, "없는 앱"))
        }

        @Test
        fun `작업과 기록 종류의 대응이 DB 판정 함수와 같다`() {
            for (operation in Operation.entries) {
                assertEquals(listOf(operation.name, "IN_PROGRESS"), classify(operation.started))
                assertEquals(listOf(operation.name, "SUCCEEDED"), classify(operation.succeeded))
                assertEquals(listOf(operation.name, "FAILED"), classify(operation.failed))
            }
        }
    }

    @Nested
    inner class Execute {
        @Test
        fun `단계를 차례로 실행하고 마무리한 뒤 시작한 사람으로 성공을 기록한다`() {
            val appId = startStop()
            val procedure = FakeStop("PRECHECK", "BACKUP")

            executor(procedure).poll()

            assertEquals(listOf("PRECHECK", "BACKUP", "complete"), procedure.calls)
            assertEquals(AppStatus.STOPPED, status(appId))
            assertEquals(
                listOf(
                    Event("STOP_STARTED", adminId, detail = "미사용"),
                    Event("STOPPED", adminId, backupKey = "backup/$appId/20261020100000.dump"),
                ),
                events(appId),
            )
            assertNull(lifecycleStateRepository.findRunningOperation(appId))
        }

        @Test
        fun `단계가 실패하면 그 단계 이름과 원인을 남기고 다음 단계는 실행하지 않는다`() {
            val appId = startStop()
            val procedure =
                FakeStop(
                    "PRECHECK",
                    "BACKUP",
                    "STOP_EXECUTION",
                    results =
                        mapOf(
                            "BACKUP" to listOf(StepResult.Fail("S3 업로드 실패")),
                        ),
                )

            executor(procedure).poll()

            assertEquals(listOf("PRECHECK", "BACKUP"), procedure.calls)
            assertEquals(AppStatus.OPERATING, status(appId))
            assertEquals(Event("STOP_FAILED", adminId, failedStep = "BACKUP", detail = "S3 업로드 실패"), events(appId).last())
        }

        @Test
        fun `재시도하면 작업을 열어 둔 채 대기 시간이 지난 뒤 그 단계부터 다시 실행한다`() {
            val appId = startStop()
            val retry = StepResult.Retry("배포 플랫폼 응답 없음", Duration.ofSeconds(30))
            val procedure = FakeStop("PRECHECK", "STOP_EXECUTION", results = mapOf("STOP_EXECUTION" to listOf(retry)))
            val executor = executor(procedure)

            executor.poll()
            executor.poll()
            assertEquals(listOf("PRECHECK", "STOP_EXECUTION"), procedure.calls)
            assertEquals(Operation.STOP, lifecycleStateRepository.findRunningOperation(appId)?.operation)

            clock.advance(Duration.ofSeconds(30))
            executor.poll()
            assertEquals(listOf("PRECHECK", "STOP_EXECUTION", "STOP_EXECUTION", "complete"), procedure.calls)
            assertEquals("STOPPED", events(appId).last().type)
        }

        @Test
        fun `단계에서 예외가 나면 실패로 닫지 않고 기본 대기 시간 뒤 다시 실행한다`() {
            val appId = startStop()
            val procedure = FakeStop("PRECHECK", throwOnce = "PRECHECK")
            val executor = executor(procedure)

            executor.poll()
            assertEquals(listOf("STOP_STARTED"), events(appId).map { it.type })

            clock.advance(StepResult.DEFAULT_RETRY_DELAY)
            executor.poll()
            assertEquals(listOf("STOP_STARTED", "STOPPED"), events(appId).map { it.type })
        }

        @Test
        fun `실패 기록에서 오류가 나면 단계를 다시 실행하지 않고 기본 대기 시간 뒤 기록만 다시 남긴다`() {
            val appId = startStop()
            val fail = StepResult.Fail("S3 업로드 실패")
            val procedure = FakeStop("PRECHECK", "BACKUP", results = mapOf("BACKUP" to listOf(fail)), failedThrowsOnce = true)
            val executor = executor(procedure)

            executor.poll()
            executor.poll()
            assertEquals(listOf("STOP_STARTED"), events(appId).map { it.type })

            clock.advance(StepResult.DEFAULT_RETRY_DELAY)
            executor.poll()

            assertEquals(listOf("PRECHECK", "BACKUP"), procedure.calls)
            assertEquals(Event("STOP_FAILED", adminId, failedStep = "BACKUP", detail = "S3 업로드 실패"), events(appId).last())
            assertNull(lifecycleStateRepository.findRunningOperation(appId))
        }

        @Test
        fun `시작한 지 30분이 지나도 재시도 중이면 관리자에게 작업 지연을 한 번만 알린다`() {
            val appId = startStop()
            val retry = StepResult.Retry("배포 플랫폼 응답 없음", Duration.ofMinutes(1))
            val procedure = FakeStop("STOP_EXECUTION", results = mapOf("STOP_EXECUTION" to List(5) { retry }))
            val executor = executor(procedure)
            val startedAt = checkNotNull(lifecycleStateRepository.findRunningOperation(appId)).startedAt.toInstant()
            clock.advance(Duration.between(clock.instant(), startedAt.plus(Duration.ofMinutes(29))))

            executor.poll()
            assertEquals(emptyList(), notices())
            repeat(2) {
                clock.advance(Duration.ofMinutes(2))
                executor.poll()
            }

            assertEquals(3, procedure.calls.size)
            assertEquals(listOf(adminId to "[작업 지연] app"), notices().map { it.first to it.second })
            assertEquals(
                "중단 작업이 STOP_EXECUTION 단계를 계속 다시 시도하고 있습니다.\n마지막 원인: 배포 플랫폼 응답 없음\n" +
                    "끝날 때까지 이 앱의 다른 작업·연장·담당 변경은 거절됩니다. 배포 플랫폼 상태와 서버 로그를 확인하세요.",
                notices().single().third,
            )
        }

        @Test
        fun `리더가 아니면 실행하지 않는다`() {
            val appId = startStop()
            val procedure = FakeStop("PRECHECK")

            executor(procedure, leader = { false }).poll()

            assertEquals(emptyList<String>(), procedure.calls)
            assertEquals(Operation.STOP, lifecycleStateRepository.findRunningOperation(appId)?.operation)
        }

        @Test
        fun `정리 2단계 전에 시작한 보관 작업은 단계 없이 실패로 닫고 앱 상태는 그대로 둔다`() {
            val appId = insertApp(AppStatus.STOPPED)
            insertEvent(appId, LifecycleEventType.ARCHIVE_STARTED, adminId)

            executor(FakeStop("PRECHECK")).poll()

            assertEquals(Event("ARCHIVE_FAILED", adminId, detail = RETIRED_DETAIL), events(appId).last())
            assertEquals(AppStatus.STOPPED, status(appId))
            assertNull(lifecycleStateRepository.findRunningOperation(appId))
        }

        @Test
        fun `절차가 없는 작업은 건드리지 않는다`() {
            val appId = insertApp(AppStatus.STOPPED)
            operationStarter.start(appId, Operation.RESTART, adminId, null)

            executor(FakeStop("PRECHECK")).poll()

            assertEquals(listOf("RESTART_STARTED"), events(appId).map { it.type })
        }
    }

    @Nested
    inner class TaskExecutor {
        @Test
        fun `실행기 빈은 알림 발송과 다른 전용 스레드 풀을 쓴다`() {
            assertSame(operationTaskExecutor, ReflectionTestUtils.getField(operationExecutor, "taskExecutor"))
            assertNotSame(applicationTaskExecutor, operationTaskExecutor)
        }

        @Test
        fun `알림 발송 실행기의 스레드가 모두 막혀도 작업 단계를 실행한다`() {
            val appId = startStop()
            var thread = ""
            val procedure = FakeStop("PRECHECK", onStep = { thread = Thread.currentThread().name })
            val release = CountDownLatch(1)
            val done = CountDownLatch(1)
            repeat(applicationTaskExecutor.corePoolSize) { applicationTaskExecutor.execute { release.await() } }
            try {
                executor(procedure, taskExecutor = { task ->
                    operationTaskExecutor.execute {
                        task.run()
                        done.countDown()
                    }
                }).poll()

                assertTrue(done.await(5, TimeUnit.SECONDS))
            } finally {
                release.countDown()
            }

            assertTrue(thread.startsWith("operation-"))
            assertEquals(AppStatus.STOPPED, status(appId))
        }
    }

    @Nested
    inner class Reconcile {
        @Test
        fun `리더가 바뀌면 새 리더가 남은 작업을 처음 단계부터 이어서 진행한다`() {
            val appId = startStop()
            val retry = StepResult.Retry("배포 플랫폼 응답 없음")
            val procedure = FakeStop("PRECHECK", "STOP_EXECUTION", results = mapOf("STOP_EXECUTION" to listOf(retry)))
            executor(procedure).poll()

            executor(procedure).poll()

            assertEquals(listOf("PRECHECK", "STOP_EXECUTION", "PRECHECK", "STOP_EXECUTION", "complete"), procedure.calls)
            assertEquals("STOPPED", events(appId).last().type)
        }

        @Test
        fun `다른 인스턴스가 이미 끝낸 작업은 결과를 다시 남기지 않는다`() {
            val appId = startStop()
            val procedure =
                FakeStop("PRECHECK", onStep = { operation -> insertEvent(operation.appId, LifecycleEventType.STOPPED, operation.actorId) })

            executor(procedure).poll()

            assertEquals(listOf("PRECHECK"), procedure.calls)
            assertEquals(listOf("STOP_STARTED", "STOPPED"), events(appId).map { it.type })
        }

        @Test
        fun `가져오기 전에 앱이 삭제됐으면 단계를 실행하지 않고 실패로 닫는다`() {
            val appId = startStop()
            dispose(appId)
            val procedure = FakeStop("PRECHECK")

            executor(procedure).poll()

            assertEquals(emptyList<String>(), procedure.calls)
            assertEquals(Event("STOP_FAILED", adminId, detail = DELETED_DETAIL), events(appId).last())
            assertEquals(AppStatus.DISPOSED, status(appId))
        }

        @Test
        fun `단계 도중 앱이 삭제되면 마무리하지 않고 삭제된 앱을 되살리지 않는다`() {
            val appId = startStop()
            val procedure = FakeStop("PRECHECK", onStep = { dispose(it.appId) })

            executor(procedure).poll()

            assertEquals(listOf("PRECHECK"), procedure.calls)
            assertEquals(Event("STOP_FAILED", adminId, detail = DELETED_DETAIL), events(appId).last())
            assertEquals(AppStatus.DISPOSED, status(appId))
        }

        @Test
        fun `단계 도중 앱이 삭제되고 단계가 실패하면 실패 단계와 실패 알림 없이 삭제로 닫는다`() {
            val appId = startStop()
            val fail = StepResult.Fail("배포 플랫폼에 서빙 전환을 요청하지 못했습니다")
            val procedure = FakeStop("STOP_SERVING", results = mapOf("STOP_SERVING" to listOf(fail)), onStep = { dispose(it.appId) })

            executor(procedure).poll()

            assertEquals(Event("STOP_FAILED", adminId, detail = DELETED_DETAIL), events(appId).last())
            assertEquals(0, procedure.failedCalls)
            assertEquals(AppStatus.DISPOSED, status(appId))
        }

        @Test
        fun `가져간 뒤 실행 전에 끝난 작업은 단계를 다시 실행하지 않는다`() {
            val appId = startStop()
            val procedure = FakeStop("PRECHECK")
            val queued = mutableListOf<Runnable>()
            executor(procedure, taskExecutor = { queued += it }).poll()
            insertEvent(appId, LifecycleEventType.STOPPED, adminId)

            queued.forEach { it.run() }

            assertEquals(emptyList<String>(), procedure.calls)
        }
    }

    /**
     * 가짜 중지 절차. 단계마다 [results]에 적힌 결과를 차례로 돌려주고, 다 쓰면 다음 단계로 간다.
     * 마무리는 앱을 `STOPPED`로 바꾸고 백업 키를 돌려준다. [failedThrowsOnce]면 처음 실패 처리에서 예외를 던져 실패 기록을 롤백시킨다.
     */
    private inner class FakeStop(
        vararg stepNames: String,
        results: Map<String, List<StepResult>> = emptyMap(),
        private val throwOnce: String? = null,
        private val onStep: (RunningOperation) -> Unit = {},
        private var failedThrowsOnce: Boolean = false,
    ) : OperationProcedure {
        val calls = mutableListOf<String>()
        var failedCalls = 0
        private val remaining = results.mapValues { ArrayDeque(it.value) }
        private var thrown = false

        override val operation = Operation.STOP

        override val steps =
            stepNames.map { name ->
                OperationStep(name) { running ->
                    calls += name
                    onStep(running)
                    if (name == throwOnce && !thrown) {
                        thrown = true
                        error("연결 끊김")
                    }
                    remaining[name]?.removeFirstOrNull() ?: StepResult.Next
                }
            }

        override fun complete(operation: RunningOperation): Completion {
            calls += "complete"
            jdbcTemplate.update("UPDATE app SET status = 'STOPPED' WHERE app_id = ?", operation.appId)
            return Completion(backupKey = "backup/${operation.appId}/20261020100000.dump")
        }

        override fun failed(
            operation: RunningOperation,
            failedStep: String,
            detail: String,
        ) {
            failedCalls++
            if (failedThrowsOnce) {
                failedThrowsOnce = false
                error("실패 알림 저장 실패")
            }
        }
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

    private data class Event(
        val type: String,
        val actorId: Long?,
        val failedStep: String? = null,
        val detail: String? = null,
        val backupKey: String? = null,
    )

    private fun executor(
        vararg procedures: OperationProcedure,
        leader: LeaderElection = LeaderElection { true },
        taskExecutor: Executor = Executor { it.run() },
    ) = OperationExecutor(leader, lifecycleStateRepository, operationResultRecorder, procedures.toList(), taskExecutor, clock)

    /** 배포 플랫폼의 프로젝트 삭제(PROJ-09)처럼 앱을 바로 폐기 상태로 바꾼다. */
    private fun dispose(appId: Long) {
        jdbcTemplate.update("UPDATE app SET status = 'DISPOSED' WHERE app_id = ?", appId)
    }

    /** 운영 중인 앱에 관리자가 사유 "미사용"으로 중지를 시작한 상태. */
    private fun startStop(): Long {
        val appId = insertApp(AppStatus.OPERATING)
        operationStarter.start(appId, Operation.STOP, adminId, "미사용")
        return appId
    }

    /** 받는 회원 ID, 제목, 내용. 저장 순서대로. */
    private fun notices(): List<Triple<Long, String, String>> =
        jdbcTemplate.query("SELECT recipient_id, title, content FROM notification ORDER BY notification_id") { rs, _ ->
            Triple(rs.getLong(1), rs.getString(2), rs.getString(3))
        }

    private fun status(appId: Long): AppStatus =
        AppStatus.valueOf(
            checkNotNull(jdbcTemplate.queryForObject("SELECT status::text FROM app WHERE app_id = ?", String::class.java, appId)),
        )

    private fun events(appId: Long): List<Event> =
        jdbcTemplate.query(
            "SELECT event_type::text, actor_id, failed_step, detail, backup_key FROM lifecycle_event WHERE app_id = ? ORDER BY lifecycle_event_id",
            { rs, _ ->
                Event(rs.getString(1), rs.getLong(2).takeUnless { rs.wasNull() }, rs.getString(3), rs.getString(4), rs.getString(5))
            },
            appId,
        )

    private fun classify(type: LifecycleEventType): List<String?> =
        jdbcTemplate.queryForObject(
            "SELECT ops_lifecycle_operation(?::lifecycle_event_type), ops_lifecycle_result(?::lifecycle_event_type)",
            { rs, _ -> listOf(rs.getString(1), rs.getString(2)) },
            type.name,
            type.name,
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

    private fun insertApp(status: AppStatus): Long =
        insertReturningId(
            "INSERT INTO app (name, type, category, owner_id, template_id, status, domain) " +
                "VALUES ('app', 'FE_BE', 'DASHBOARD', ?, ?, ?::app_status, 'app') RETURNING app_id",
            ownerId,
            templateId,
            status.name,
        )

    private fun insertEvent(
        appId: Long,
        type: LifecycleEventType,
        actorId: Long?,
    ) {
        jdbcTemplate.update(
            "INSERT INTO lifecycle_event (app_id, event_type, actor_id) VALUES (?, ?::lifecycle_event_type, ?)",
            appId,
            type.name,
            actorId,
        )
    }

    private companion object {
        const val DELETED_DETAIL = "앱이 배포 플랫폼에서 삭제되어 작업을 마치지 않았습니다"
        const val RETIRED_DETAIL = "정리 2단계에서 없앤 작업이라 마치지 않았습니다. 앱 상태는 그대로입니다"
    }
}
