package kr.co.gscode.management.global.leader

import kr.co.gscode.management.OpsIntegrationTest
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.domain.RunningOperation
import kr.co.gscode.management.lifecycle.repository.LifecycleStateRepository
import kr.co.gscode.management.lifecycle.service.Completion
import kr.co.gscode.management.lifecycle.service.OperationExecutor
import kr.co.gscode.management.lifecycle.service.OperationProcedure
import kr.co.gscode.management.lifecycle.service.OperationResultRecorder
import kr.co.gscode.management.lifecycle.service.OperationStarter
import kr.co.gscode.management.lifecycle.service.OperationStep
import kr.co.gscode.management.lifecycle.service.StepResult
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Clock
import java.util.concurrent.Executor
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 리더 선출(기능 명세서 0.7)을 실제 PostgreSQL로 검증합니다. 배포 교체 중 겹치는 옛·새 인스턴스는 [AdvisoryLockLeaderElection]을 여러 개 만들어 흉내 내고,
 * 앱이 띄운 리더 선출(키 1610161)과 겹치지 않게 테스트 전용 키를 씁니다.
 */
class AdvisoryLockLeaderElectionTests : OpsIntegrationTest() {
    @Autowired
    lateinit var connectionDetails: JdbcConnectionDetails

    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    lateinit var lifecycleStateRepository: LifecycleStateRepository

    @Autowired
    lateinit var operationResultRecorder: OperationResultRecorder

    @Autowired
    lateinit var operationStarter: OperationStarter

    @Autowired
    lateinit var clock: Clock

    private val elections = mutableListOf<AdvisoryLockLeaderElection>()

    @AfterEach
    fun closeElections() = elections.forEach { it.close() }

    @Test
    fun `두 인스턴스가 동시에 잠금을 시도하면 하나만 리더다`() {
        val first = election()
        val second = election()

        first.refresh()
        second.refresh()
        first.refresh()
        second.refresh()

        assertTrue(first.isLeader())
        assertFalse(second.isLeader())
    }

    @Test
    fun `리더의 DB 세션이 끊기면 바로 물러나고 다른 인스턴스가 다음 확인 때 리더가 된다`() {
        val first = election()
        val second = election()
        first.refresh()
        second.refresh()

        terminateLockHolder()
        becomeLeader(second)
        first.refresh()

        assertTrue(second.isLeader())
        assertFalse(first.isLeader())
    }

    @Test
    fun `리더가 내려가면 잠금을 놓아 다른 인스턴스가 이어받는다`() {
        val first = election()
        val second = election()
        first.refresh()
        second.refresh()

        first.close()
        becomeLeader(second)

        assertFalse(first.isLeader())
        assertTrue(second.isLeader())
    }

    @Test
    fun `리더가 바뀌면 새 리더의 작업 실행기가 진행 중 작업을 처음 단계부터 이어서 끝낸다`() {
        val appId = startStop()
        val first = election()
        val second = election()
        first.refresh()
        second.refresh()
        val procedure = RetryOnceStop()

        executor(first, procedure).poll()
        terminateLockHolder()
        becomeLeader(second)
        first.refresh()
        executor(first, procedure).poll()
        executor(second, procedure).poll()

        assertEquals(listOf("PRECHECK", "STOP_EXECUTION", "PRECHECK", "STOP_EXECUTION", "complete"), procedure.calls)
        assertEquals("STOPPED", jdbcTemplate.queryForObject("SELECT status::text FROM app WHERE app_id = ?", String::class.java, appId))
    }

    private fun election() = AdvisoryLockLeaderElection(connectionDetails, LeaderElectionProperties(TEST_LOCK_KEY)).also { elections += it }

    private fun executor(
        leader: LeaderElection,
        procedure: OperationProcedure,
    ) = OperationExecutor(leader, lifecycleStateRepository, operationResultRecorder, listOf(procedure), Executor { it.run() }, clock)

    /** 잠금을 가진 DB 세션을 서버에서 끊는다(네트워크 단절·리더 장애). */
    private fun terminateLockHolder() {
        jdbcTemplate.queryForList(
            "SELECT pg_terminate_backend(pid) FROM pg_locks WHERE locktype = 'advisory' AND classid = 0 AND objid::bigint = ? AND granted",
            Boolean::class.java,
            TEST_LOCK_KEY,
        )
    }

    /** 서버가 끊긴 세션의 잠금을 푸는 데 잠깐 걸리므로, 리더가 될 때까지 최대 2초 동안 다시 확인한다. */
    private fun becomeLeader(election: AdvisoryLockLeaderElection) {
        repeat(20) {
            election.refresh()
            if (election.isLeader()) return
            Thread.sleep(100)
        }
    }

    /** 운영 중인 앱에 관리자가 중지를 시작한 상태. */
    private fun startStop(): Long {
        jdbcTemplate.execute("TRUNCATE lifecycle_event, app, template, member RESTART IDENTITY CASCADE")
        val adminId =
            checkNotNull(
                jdbcTemplate.queryForObject(
                    "INSERT INTO member (name, sso_subject, employee_no, email, role) " +
                        "VALUES ('admin', 'sso-admin', 'E-admin', 'admin@example.com', 'ADMIN') RETURNING member_id",
                    Long::class.java,
                ),
            )
        val templateId =
            checkNotNull(
                jdbcTemplate.queryForObject(
                    "INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id",
                    Long::class.java,
                ),
            )
        val appId =
            checkNotNull(
                jdbcTemplate.queryForObject(
                    "INSERT INTO app (name, type, category, owner_id, template_id, status, domain, deploy_image_name) " +
                        "VALUES ('앱', 'FE_BE_DB', 'DASHBOARD', ?, ?, 'OPERATING', 'sales', 'sales:v1') RETURNING app_id",
                    Long::class.java,
                    adminId,
                    templateId,
                ),
            )
        operationStarter.start(appId, Operation.STOP, adminId, "미사용")
        return appId
    }

    /** 실행 정지 단계가 처음 한 번은 재시도로 끝나는 가짜 중지 절차. */
    private inner class RetryOnceStop : OperationProcedure {
        val calls = mutableListOf<String>()
        private var retried = false

        override val operation = Operation.STOP

        override val steps =
            listOf(
                OperationStep("PRECHECK") {
                    calls += "PRECHECK"
                    StepResult.Next
                },
                OperationStep("STOP_EXECUTION") {
                    calls += "STOP_EXECUTION"
                    if (retried) {
                        StepResult.Next
                    } else {
                        retried = true
                        StepResult.Retry("배포 플랫폼 응답 없음")
                    }
                },
            )

        override fun complete(operation: RunningOperation): Completion {
            calls += "complete"
            jdbcTemplate.update("UPDATE app SET status = 'STOPPED' WHERE app_id = ?", operation.appId)
            return Completion()
        }
    }

    private companion object {
        /** 앱의 리더 선출(1610161)과 겹치지 않는 테스트 전용 키 */
        const val TEST_LOCK_KEY = 9_990_161L
    }
}
