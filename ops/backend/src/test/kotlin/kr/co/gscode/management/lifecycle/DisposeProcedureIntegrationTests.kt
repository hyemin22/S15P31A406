package kr.co.gscode.management.lifecycle

import jakarta.persistence.EntityManager
import kr.co.gscode.management.OpsIntegrationTest
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.lifecycle.client.DeploymentRuntimeClient
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.repository.AppRuntimeRepository
import kr.co.gscode.management.lifecycle.repository.LifecycleStateRepository
import kr.co.gscode.management.lifecycle.service.DisposeProcedure
import kr.co.gscode.management.lifecycle.service.OperationExecutor
import kr.co.gscode.management.lifecycle.service.OperationResultRecorder
import kr.co.gscode.management.lifecycle.service.OperationStarter
import kr.co.gscode.management.lifecycle.service.StartResult
import kr.co.gscode.management.notification.service.NotificationSender
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Clock
import java.time.OffsetDateTime
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** 최종 삭제는 모든 전용 리소스 삭제가 성공한 뒤에만 완료한다. */
class DisposeProcedureIntegrationTests : OpsIntegrationTest() {
    @Autowired lateinit var jdbc: JdbcTemplate

    @Autowired lateinit var starter: OperationStarter

    @Autowired lateinit var states: LifecycleStateRepository

    @Autowired lateinit var recorder: OperationResultRecorder

    @Autowired lateinit var apps: AppRuntimeRepository

    @Autowired lateinit var notifications: NotificationSender

    @Autowired lateinit var entityManager: EntityManager
    private var appId = 0L
    private var ownerId = 0L
    private var adminId = 0L
    private var calls = 0
    private var failing = false
    private val clock = Clock.systemUTC()
    private val runtime =
        object : DeploymentRuntimeClient {
            override fun cancelReview(
                projectId: Long,
                reason: String,
                actorId: Long?,
            ) = Unit

            override fun setExecution(
                projectId: Long,
                env: AppEnv,
                running: Boolean,
            ) = Unit

            override fun deleteResources(projectId: Long) = error("최종 삭제 계약을 써야 함")

            override fun deleteDataVolume(projectId: Long) = error("앱 DB 계약을 써야 함")

            override fun deleteConfig(projectId: Long) = error("최종 삭제 계약에 포함됨")

            override fun checkRestart(projectId: Long) = error("최종 삭제는 재시작 전 점검을 하지 않음")

            override fun startupFailure(
                projectId: Long,
                env: AppEnv,
                since: OffsetDateTime,
            ) = error("최종 삭제는 기동을 기다리지 않음")

            override fun purgeApp(
                projectId: Long,
                operationId: Long,
            ) {
                assertEquals(appId, projectId)
                calls++
                if (failing) error("일부 리소스 삭제 실패")
            }
        }

    @BeforeEach
    fun setup() {
        jdbc.execute("TRUNCATE lifecycle_event, notification, publish_request, app, template, member RESTART IDENTITY CASCADE")
        ownerId =
            checkNotNull(
                jdbc.queryForObject(
                    "INSERT INTO member(email,name,role,sso_subject) VALUES ('owner@example.com','담당자','DEVELOPER','test-owner') RETURNING member_id",
                    Long::class.java,
                ),
            )
        adminId =
            checkNotNull(
                jdbc.queryForObject(
                    "INSERT INTO member(email,name,role,sso_subject) VALUES ('admin@example.com','관리자','ADMIN','test-admin') RETURNING member_id",
                    Long::class.java,
                ),
            )
        val template =
            jdbc.queryForObject(
                "INSERT INTO template(name,repo_url) VALUES ('fullstack','templates/fullstack') RETURNING template_id",
                Long::class.java,
            )
        appId =
            checkNotNull(
                jdbc.queryForObject(
                    "INSERT INTO app(name,domain,type,category,status,owner_id,template_id) VALUES ('삭제 앱','delete-app','FE_BE','ETC','STOPPED',?,?) RETURNING app_id",
                    Long::class.java,
                    ownerId,
                    template,
                ),
            )
        calls = 0
        failing = false
    }

    @Test
    fun `자원을 모두 삭제하면 앱과 감사 이력은 남기고 복구할 수 없게 한다`() {
        starter.start(appId, Operation.DISPOSE, null, "중단 후 90일")
        executor().poll()
        assertEquals(1, calls)
        assertEquals("DISPOSED", jdbc.queryForObject("SELECT status::text FROM app WHERE app_id = ?", String::class.java, appId))
        assertEquals(listOf("DISPOSE_STARTED", "DISPOSED", "PURGED"), events())
        assertEquals(false, jdbc.queryForObject("SELECT ops_app_restorable(?)", Boolean::class.java, appId))
        assertNull(states.findRunningOperation(appId))
        assertEquals(
            setOf(ownerId to "[삭제] 삭제 앱"),
            jdbc
                .query("SELECT recipient_id, title FROM notification", { rs, _ -> rs.getLong(1) to rs.getString(2) })
                .toSet(),
        )
    }

    @Test
    fun `일부 삭제 실패는 중단 상태와 열린 작업을 유지하고 새 리더가 처음부터 재시도한다`() {
        failing = true
        starter.start(appId, Operation.DISPOSE, null, "삭제")
        executor().poll()
        assertEquals("STOPPED", jdbc.queryForObject("SELECT status::text FROM app WHERE app_id = ?", String::class.java, appId))
        assertEquals(Operation.DISPOSE, states.findRunningOperation(appId)?.operation)
        failing = false
        executor().poll()
        assertEquals(2, calls)
        assertEquals(listOf("DISPOSE_STARTED", "DISPOSED", "PURGED"), events())
    }

    @Test
    fun `공개 승인을 반영하는 중이면 삭제를 시작하지 않는다`() {
        insertPromoting()
        assertEquals(StartResult.Promoting, starter.start(appId, Operation.DISPOSE, null, "삭제"))
        assertNull(states.findRunningOperation(appId))
        assertEquals(0, calls)
    }

    @Test
    fun `시작한 뒤 공개 승인이 반영되어 운영 중이 된 앱은 지우지 않고 실패로 닫는다`() {
        starter.start(appId, Operation.DISPOSE, null, "삭제")
        // 리더 교체 등으로 단계가 늦게 실행되는 사이 승인 반영이 앱을 운영 중으로 바꿨다.
        jdbc.update(
            "INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status, closed_at) VALUES (?, ?, 'img', '변경', 'APPROVED', now())",
            appId,
            ownerId,
        )
        jdbc.update("UPDATE app SET status = 'OPERATING' WHERE app_id = ?", appId)
        executor().poll()
        assertEquals(0, calls)
        assertEquals("OPERATING", jdbc.queryForObject("SELECT status::text FROM app WHERE app_id = ?", String::class.java, appId))
        assertEquals(listOf("DISPOSE_STARTED", "DISPOSE_FAILED"), events())
    }

    @Test
    fun `시작한 뒤 공개 승인 전환이 보이면 자원을 지우지 않고 실패로 닫는다`() {
        starter.start(appId, Operation.DISPOSE, null, "삭제")
        insertPromoting()
        executor().poll()
        assertEquals(0, calls)
        assertEquals("STOPPED", jdbc.queryForObject("SELECT status::text FROM app WHERE app_id = ?", String::class.java, appId))
        assertNull(states.findRunningOperation(appId))
        assertEquals(
            listOf("DISPOSE_FAILED", "CHECK_PROMOTION", "공개 승인한 앱 DB를 전환하는 중이라 삭제할 수 없습니다. 전환이 끝난 뒤 앱 상태를 확인하세요"),
            jdbc.queryForObject(
                "SELECT ARRAY[event_type::text, failed_step, detail] FROM lifecycle_event WHERE app_id = ? ORDER BY lifecycle_event_id DESC LIMIT 1",
                { rs, _ -> (rs.getArray(1).array as Array<*>).map { it as String } },
                appId,
            ),
        )
    }

    @Test
    fun `삭제 중에는 같은 앱의 복구가 시작되지 않는다`() {
        starter.start(appId, Operation.DISPOSE, null, "삭제")
        assertIs<StartResult.Busy>(starter.start(appId, Operation.RESTART, null, null))
        assertEquals(0, calls)
    }

    private fun insertPromoting() {
        jdbc.update(
            "INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status, closed_at, " +
                "promotion_step, promotion_step_at) VALUES (?, ?, 'img', '변경', 'PROMOTING', now(), 'MIGRATE', now())",
            appId,
            ownerId,
        )
    }

    private fun executor() =
        OperationExecutor(
            { true },
            states,
            recorder,
            listOf(DisposeProcedure(runtime, apps, notifications, entityManager)),
            { it.run() },
            clock,
        )

    private fun events(): List<String> =
        jdbc
            .queryForList(
                "SELECT event_type::text FROM lifecycle_event WHERE app_id = ? ORDER BY lifecycle_event_id",
                String::class.java,
                appId,
            ).filterNotNull()
}
