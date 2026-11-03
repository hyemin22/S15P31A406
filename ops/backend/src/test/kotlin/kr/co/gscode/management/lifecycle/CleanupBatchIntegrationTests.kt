package kr.co.gscode.management.lifecycle

import jakarta.persistence.EntityManager
import kr.co.gscode.management.OpsIntegrationTest
import kr.co.gscode.management.app.repository.AppRepository
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.lifecycle.client.DeploymentRuntimeClient
import kr.co.gscode.management.lifecycle.domain.LifecycleState
import kr.co.gscode.management.lifecycle.repository.LifecycleStateRepository
import kr.co.gscode.management.lifecycle.service.AppOperationLock
import kr.co.gscode.management.lifecycle.service.CleanupBatch
import kr.co.gscode.management.lifecycle.service.LifecycleEventRecorder
import kr.co.gscode.management.lifecycle.service.OperationStarter
import kr.co.gscode.management.notification.service.NotificationSender
import kr.co.gscode.management.usage.repository.AppDailyAccessRepository
import kr.co.gscode.management.usage.service.AccessSyncService
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.assertEquals

/**
 * 00:30 정리 배치(기능 명세서 0.5, 9.3.2·9.3.3·9.3.7~9.3.9·9.3.14)를 실제 PostgreSQL로 검증합니다.
 * 오늘은 2026-10-20(KST)로 고정하고, 접속 반영은 접속 기록 조회 가짜로 성공·실패·수집 공백을 정합니다.
 * 배치는 작업의 시작 기록만 남기므로 실행기는 돌리지 않습니다.
 */
class CleanupBatchIntegrationTests : OpsIntegrationTest() {
    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    lateinit var lifecycleStateRepository: LifecycleStateRepository

    @Autowired
    lateinit var appOperationLock: AppOperationLock

    @Autowired
    lateinit var lifecycleEventRecorder: LifecycleEventRecorder

    @Autowired
    lateinit var operationStarter: OperationStarter

    @Autowired
    lateinit var notificationSender: NotificationSender

    @Autowired
    lateinit var entityManager: EntityManager

    @Autowired
    lateinit var transactionTemplate: TransactionTemplate

    @Autowired
    lateinit var appRepository: AppRepository

    @Autowired
    lateinit var jdbcClient: JdbcClient

    private val today = LocalDate.of(2026, 10, 20)
    private val clock = Clock.fixed(Instant.parse("2026-10-19T15:30:00Z"), ZoneId.of("Asia/Seoul"))

    /** 접속 반영 결과: 정상, 수집 공백일 있음, 실패 */
    private var access = Access.OK
    private var adminId = 0L
    private var ownerId = 0L
    private var templateId = 0L
    private var appSeq = 0

    /** 접속 반영을 부른 횟수. 배치가 실행된 횟수와 같다. */
    private var syncCount = 0

    /** 배포 플랫폼 가짜가 받은 호출(최종 정리) */
    private val deploymentCalls = mutableListOf<String>()

    /** true면 배포 플랫폼 가짜가 실패한다. */
    private var deploymentFails = false

    private enum class Access { OK, GAP, FAIL }

    /** 테스트가 옮기는 시계 */
    private class MovableClock(
        var now: Instant,
    ) : Clock() {
        override fun getZone(): ZoneId = ZoneId.of("Asia/Seoul")

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = now
    }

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

    @Nested
    inner class OwnerNotice {
        @Test
        fun `미접속 23일째 앱의 담당자와 관리자에게 중단을 예고하고 중단 예정일을 미접속 30일째로 기록한다`() {
            val due = insertApp(lastAccessDaysAgo = 23)
            insertApp(lastAccessDaysAgo = 22)

            batch().run(today)

            assertEquals(listOf(Event(due, "OWNER_NOTIFIED", "수신: 담당자 owner·관리자", today.plusDays(7))), events())
            assertEquals(
                listOf(Notice(adminId, "[중단 예고] app-1"), Notice(ownerId, "[중단 예고] app-1")),
                notices().sortedBy { it.recipientId },
            )
            assertEquals(
                "app-1을(를) 30일간 사용하지 않으면 2026-10-27에 앱 DB를 백업한 뒤 중단합니다.\n마지막 접속: 2026-09-27\n" +
                    "계속 쓰려면 중단 예정일 전에 앱에 접속하거나 사용 기간을 연장하세요. " +
                    "중단 후 90일이 지나면 저장소·이미지·백업과 전용 리소스를 영구 삭제합니다.",
                jdbcTemplate.queryForObject("SELECT DISTINCT content FROM notification", String::class.java),
            )
        }

        @Test
        fun `예고 없이 미접속 30일이 지난 앱도 바로 중단하지 않고 예고 7일 뒤로 중단 예정일을 잡는다`() {
            val appId = insertApp(lastAccessDaysAgo = 40)

            batch().run(today)

            assertEquals(listOf(Event(appId, "OWNER_NOTIFIED", "수신: 담당자 owner·관리자", today.plusDays(7))), events())
        }

        @Test
        fun `담당자가 퇴사했으면 관리자에게 보내고 담당 변경·연장이 필요하다고 남긴다`() {
            jdbcTemplate.update("UPDATE member SET status = 'INACTIVE' WHERE member_id = ?", ownerId)
            val appId = insertApp(lastAccessDaysAgo = 23)

            batch().run(today)

            assertEquals(
                listOf(Event(appId, "OWNER_NOTIFIED", "수신: 관리자(담당자 퇴사, 담당 변경 또는 연장 필요)", today.plusDays(7))),
                events(),
            )
            assertEquals(listOf(Notice(adminId, "[중단 예고] app-1")), notices())
        }

        @Test
        fun `같은 날 다시 실행해도 유효한 예고가 있으면 다시 보내지 않는다`() {
            insertApp(lastAccessDaysAgo = 23)

            batch().run(today)
            batch().run(today)

            assertEquals(1, events().size)
            assertEquals(2, notices().size)
        }
    }

    @Nested
    inner class AutoStop {
        @Test
        fun `응답 기한이 지난 앱은 무응답 사유로 자동 중지를 시작한다`() {
            val appId = notifiedApp(notifiedDaysAgo = 7, respondInDays = 0)

            batch().run(today)

            assertEquals(Event(appId, "STOP_STARTED", "무응답", null), events(appId).last())
        }

        @Test
        fun `같은 알림에 자동 중지가 3번 실패했으면 다시 시작하지 않는다`() {
            val appId = notifiedApp(notifiedDaysAgo = 10, respondInDays = -3)
            repeat(3) { insertEvent(appId, "STOP_FAILED", today.minusDays(2L - it)) }

            batch().run(today)

            assertEquals(0, events(appId).count { it.type == "STOP_STARTED" })
        }

        @Test
        fun `같은 날 다시 실행해도 오늘 실패한 자동 중지는 다시 시작하지 않는다`() {
            val appId = notifiedApp(notifiedDaysAgo = 7, respondInDays = 0)
            insertEvent(appId, "STOP_STARTED", today)
            insertEvent(appId, "STOP_FAILED", today)

            batch().run(today)

            assertEquals(1, events(appId).count { it.type == "STOP_STARTED" })
        }

        @Test
        fun `수집 공백일이 있으면 중단 예고·자동 중단은 건너뛰고 삭제는 한다`() {
            access = Access.GAP
            val notNotified = insertApp(lastAccessDaysAgo = 40)
            val stopTarget = notifiedApp(notifiedDaysAgo = 7, respondInDays = 0)
            val disposeTarget = stoppedApp(stoppedDaysAgo = 90)
            insertEvent(disposeTarget, "DISPOSE_NOTIFIED", today.minusDays(7))

            batch().run(today)

            assertEquals(emptyList(), events(notNotified))
            assertEquals(listOf("OWNER_NOTIFIED"), events(stopTarget).map { it.type })
            assertEquals("DISPOSE_STARTED", events(disposeTarget).last().type)
        }

        @Test
        fun `접속 반영이 실패해도 같은 규칙으로 건너뛰고 관리자에게 실패를 알린다`() {
            access = Access.FAIL
            val stopTarget = notifiedApp(notifiedDaysAgo = 10, respondInDays = -3)

            batch().run(today)

            assertEquals(0, events(stopTarget).count { it.type == "STOP_STARTED" })
            assertEquals(Notice(adminId, "[접속 반영 실패]"), notices().first())
        }
    }

    /** 00:30에 놓친 배치를 그날 따라잡는다(0.5). 10분마다 확인하고 하루에 한 번만 실행한다. */
    @Nested
    inner class Schedule {
        @Test
        fun `00시 30분 전에는 실행하지 않고, 지나면 처음 확인 때 한 번만 실행한다`() {
            val clock = MovableClock(Instant.parse("2026-10-19T15:20:00Z"))
            val batch = batch(clock)

            batch.runDaily()
            assertEquals(0, syncCount)

            clock.now = Instant.parse("2026-10-20T03:10:00Z")
            batch.runDaily()
            batch.runDaily()
            assertEquals(1, syncCount)

            clock.now = Instant.parse("2026-10-20T15:30:00Z")
            batch.runDaily()
            assertEquals(2, syncCount)
        }

        @Test
        fun `앱 목록을 읽다 예외가 나면 그날 실행하지 않은 것으로 두고 다음 확인 때 다시 실행한다`() {
            val appId = notifiedApp(notifiedDaysAgo = 10, respondInDays = -3)
            var failures = 1
            val flaky =
                object : LifecycleStateRepository(jdbcClient) {
                    override fun findUndisposed(today: LocalDate): List<LifecycleState> {
                        if (failures-- > 0) error("DB 일시 장애")
                        return super.findUndisposed(today)
                    }
                }
            val batch = batch(MovableClock(Instant.parse("2026-10-20T03:10:00Z")), flaky)

            batch.runDaily()
            assertEquals(0, events(appId).count { it.type == "STOP_STARTED" })

            batch.runDaily()
            batch.runDaily()
            assertEquals(1, events(appId).count { it.type == "STOP_STARTED" })
            assertEquals(2, syncCount)
        }
    }

    /** 정리 2단계(ADR 0039): 중단 83일째 삭제 예고, 90일째(예고가 늦으면 예고 7일 뒤) 삭제. */
    @Nested
    inner class NoticeAndDispose {
        @Test
        fun `중단 83일째에 담당자와 관리자에게 삭제를 한 번 예고한다`() {
            val due = stoppedApp(stoppedDaysAgo = 83)
            val notYet = stoppedApp(stoppedDaysAgo = 82)

            batch().run(today)
            batch().run(today)

            assertEquals(listOf("STOPPED", "DISPOSE_NOTIFIED"), events(due).map { it.type })
            assertEquals(listOf("STOPPED"), events(notYet).map { it.type })
            assertEquals(
                listOf(Notice(adminId, "[삭제 예고] app-1"), Notice(ownerId, "[삭제 예고] app-1")),
                notices().sortedBy { it.recipientId },
            )
            assertEquals(
                "app-1을(를) 2026-10-27에 영구 삭제합니다.\n" +
                    "저장소·이미지·백업과 전용 리소스를 삭제하면 복구할 수 없습니다.\n" +
                    "계속 쓰려면 삭제 예정일 전에 관리자에게 복구를 요청하세요.",
                jdbcTemplate.queryForObject("SELECT DISTINCT content FROM notification", String::class.java),
            )
        }

        @Test
        fun `재시작했다가 다시 중지되면 새 중지에 대해 다시 예고한다`() {
            val appId = stoppedApp(stoppedDaysAgo = 100)
            insertEvent(appId, "DISPOSE_NOTIFIED", today.minusDays(17))
            insertEvent(appId, "STOPPED", today.minusDays(84))

            batch().run(today)

            assertEquals("DISPOSE_NOTIFIED", events(appId).last().type)
        }

        @Test
        fun `중단 90일이 지나고 예고 7일이 지난 앱은 삭제를, 89일이면 시작하지 않는다`() {
            val due = stoppedApp(stoppedDaysAgo = 90)
            insertEvent(due, "DISPOSE_NOTIFIED", today.minusDays(7))
            val notYet = stoppedApp(stoppedDaysAgo = 89)
            insertEvent(notYet, "DISPOSE_NOTIFIED", today.minusDays(6))

            batch().run(today)

            assertEquals(Event(due, "DISPOSE_STARTED", null, null), events(due).last())
            assertEquals(listOf("STOPPED", "DISPOSE_NOTIFIED"), events(notYet).map { it.type })
        }

        @Test
        fun `대상을 고른 뒤 확인용 배포로 삭제 예정일이 미뤄졌으면 삭제를 시작하지 않는다`() {
            val appId = stoppedApp(stoppedDaysAgo = 90)
            insertEvent(appId, "DISPOSE_NOTIFIED", today.minusDays(7))
            // 배치가 대상을 고른 직후, 담당자가 중단 중에 확인용 배포를 해 사용 일시가 오늘로 남는다(S15P31A406-399).
            val redeployedMeanwhile =
                object : LifecycleStateRepository(jdbcClient) {
                    override fun findUndisposed(today: LocalDate): List<LifecycleState> =
                        super.findUndisposed(today).also {
                            jdbcTemplate.update("UPDATE app SET last_accessed_at = ? WHERE app_id = ?", kst(today), appId)
                        }
                }

            batch(stateRepository = redeployedMeanwhile).run(today)

            assertEquals(listOf("STOPPED", "DISPOSE_NOTIFIED"), events(appId).map { it.type })
        }

        @Test
        fun `예고 없이 90일이 지난 이전 중단 앱은 새로 예고하고 7일 뒤에 삭제한다`() {
            val appId = stoppedApp(stoppedDaysAgo = 100)
            // 정책 변경 전의 예고(중단 23일째 비활성 예고)는 삭제 예고로 치지 않는다.
            insertEvent(appId, "DISPOSE_NOTIFIED", today.minusDays(77))
            assertEquals(today.plusDays(7), lifecycleStateRepository.findByAppIds(listOf(appId), today).single().nextStageOn)

            batch().run(today)

            assertEquals(listOf("STOPPED", "DISPOSE_NOTIFIED", "DISPOSE_NOTIFIED"), events(appId).map { it.type })
        }

        @Test
        fun `이전 보관 앱도 삭제를 예고한 뒤 7일 뒤에 삭제한다`() {
            val appId = insertApp(status = "ARCHIVED")
            insertEvent(appId, "STOPPED", today.minusDays(95))
            insertEvent(appId, "ARCHIVED", today.minusDays(5))

            batch().run(today)

            assertEquals(Event(appId, "DISPOSE_NOTIFIED", null, null), events(appId).last())
            assertEquals(2, notices().size)
        }

        @Test
        fun `작업이 진행 중인 앱은 다시 시작하지 않고 예고도 보내지 않는다`() {
            val appId = stoppedApp(stoppedDaysAgo = 100)
            insertEvent(appId, "RESTART_STARTED", today, actorId = adminId)

            batch().run(today)

            assertEquals(listOf("STOPPED", "RESTART_STARTED"), events(appId).map { it.type })
        }
    }

    /** 이전 비활성 앱 삭제(9.3.14): 백업 삭제일(백업이 없으면 비활성일 + 90)에 삭제 작업을 시작하고, 7일 전에 예고한다. */
    @Nested
    inner class Purge {
        @Test
        fun `백업 삭제일이 된 이전 비활성 앱은 삭제를 한 번 시작하고, 기한 7일 전부터는 삭제를 예고한다`() {
            val due = disposedApp(disposedDaysAgo = 90)
            val notYet = disposedApp(disposedDaysAgo = 89)

            batch().run(today)
            batch().run(today)

            assertEquals(emptyList(), deploymentCalls)
            assertEquals(listOf("DISPOSED", "DISPOSE_STARTED"), events(due).map { it.type })
            assertEquals(listOf("DISPOSED", "DISPOSE_NOTIFIED"), events(notYet).map { it.type })
            // 결과 알림은 비동기 삭제 절차가 보내고, 백업 삭제일은 backup/ 수명 주기라 미루지 않는다.
            assertEquals(
                listOf(Notice(adminId, "[삭제 예고] app-2"), Notice(ownerId, "[삭제 예고] app-2")),
                notices().sortedBy { it.recipientId },
            )
        }

        @Test
        fun `복구 중이거나, 복구한 뒤 지웠거나, 배포 플랫폼에서 지운 앱은 최종 정리하지 않는다`() {
            val restoring = disposedApp(disposedDaysAgo = 100)
            insertEvent(restoring, "RESTORE_STARTED", today, actorId = adminId)
            val restoredThenDeleted = disposedApp(disposedDaysAgo = 100)
            insertEvent(restoredThenDeleted, "RESTORED", today.minusDays(95), actorId = adminId)
            insertApp(status = "DISPOSED")

            batch().run(today)

            assertEquals(emptyList(), deploymentCalls)
            assertEquals(emptyList(), events().filter { it.type == "PURGED" })
        }

        @Test
        fun `자원을 지우지 못하면 기록하지 않고 다음 실행 때 다시 지운다`() {
            val appId = disposedApp(disposedDaysAgo = 90)
            deploymentFails = true

            batch().run(today)
            deploymentFails = false
            batch().run(today)

            assertEquals(listOf("DISPOSED", "DISPOSE_STARTED"), events(appId).map { it.type })
        }
    }

    @Test
    fun `마지막 단계로 100일 지난 접속 기록을 지운다`() {
        val appId = insertApp()
        listOf(100L, 101L).forEach {
            jdbcTemplate.update(
                "INSERT INTO app_daily_access (app_id, env, member_id, access_date, last_accessed_at) VALUES (?, 'DEV', ?, ?, ?)",
                appId,
                ownerId,
                today.minusDays(it),
                kst(today.minusDays(it)),
            )
        }

        batch().run(today)

        assertEquals(
            listOf(today.minusDays(100)),
            jdbcTemplate.query("SELECT access_date FROM app_daily_access") { rs, _ -> rs.getObject(1, LocalDate::class.java) },
        )
    }

    private fun batch(
        clock: Clock = this.clock,
        stateRepository: LifecycleStateRepository = lifecycleStateRepository,
    ) = CleanupBatch(
        { true },
        AccessSyncService(FakeAccess(), appRepository, notificationSender, transactionTemplate),
        stateRepository,
        appOperationLock,
        lifecycleEventRecorder,
        operationStarter,
        RecordingDeployment(),
        notificationSender,
        entityManager,
        transactionTemplate,
        clock,
    )

    /**
     * 접속 기록 조회 가짜. 접속 갱신은 없고, [access]에 따라 매일 접속이 있거나(정상) 없거나(공백) 실패한다.
     * 오래된 접속 기록 삭제는 실제 테이블에서 한다.
     */
    private inner class FakeAccess : AppDailyAccessRepository(jdbcClient) {
        override fun findLastAccessByApp(
            from: LocalDate,
            to: LocalDate,
        ): Map<Long, OffsetDateTime> {
            syncCount++
            if (access == Access.FAIL) error("접속 기록 조회 실패")
            return emptyMap()
        }

        override fun findAccessDates(
            from: LocalDate,
            to: LocalDate,
        ): Set<LocalDate> =
            if (access == Access.GAP) {
                emptySet()
            } else {
                generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(to) }.toSet()
            }
    }

    /** 배포 플랫폼 가짜. 정리 배치는 최종 정리에서 자원 제거와 설정 삭제만 요청한다. */
    private inner class RecordingDeployment : DeploymentRuntimeClient {
        override fun cancelReview(
            projectId: Long,
            reason: String,
            actorId: Long?,
        ) = error("정리 배치는 심사 취소를 요청하지 않습니다")

        override fun setExecution(
            projectId: Long,
            env: AppEnv,
            running: Boolean,
        ) = error("정리 배치는 실행을 바꾸지 않습니다")

        override fun deleteResources(projectId: Long) = record("delete resources $projectId")

        override fun deleteDataVolume(projectId: Long) = error("정리 배치는 데이터 볼륨을 지우지 않습니다")

        override fun deleteConfig(projectId: Long) = record("delete config $projectId")

        override fun checkRestart(projectId: Long) = error("정리 배치는 재시작 전 점검을 하지 않습니다")

        override fun startupFailure(
            projectId: Long,
            env: AppEnv,
            since: OffsetDateTime,
        ) = error("정리 배치는 기동을 기다리지 않습니다")

        private fun record(call: String) {
            check(!deploymentFails) { "$call 실패" }
            deploymentCalls += call
        }
    }

    private data class Event(
        val appId: Long,
        val type: String,
        val detail: String?,
        val respondUntil: LocalDate?,
    )

    private data class Notice(
        val recipientId: Long,
        val title: String,
    )

    private fun events(appId: Long? = null): List<Event> =
        jdbcTemplate.query(
            "SELECT app_id, event_type::text, detail, respond_until FROM lifecycle_event " +
                "WHERE (?::bigint IS NULL OR app_id = ?) ORDER BY lifecycle_event_id",
            { rs, _ -> Event(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getObject(4, LocalDate::class.java)) },
            appId,
            appId,
        )

    private fun notices(): List<Notice> =
        jdbcTemplate.query("SELECT recipient_id, title FROM notification ORDER BY notification_id") { rs, _ ->
            Notice(rs.getLong(1), rs.getString(2))
        }

    /** 오늘로부터 [notifiedDaysAgo]일 전에 알림을 받았고 응답 기한이 [respondInDays]일 뒤인 비활성 앱. */
    private fun notifiedApp(
        notifiedDaysAgo: Long,
        respondInDays: Long,
    ): Long {
        val appId = insertApp(lastAccessDaysAgo = 40)
        jdbcTemplate.update(
            "INSERT INTO lifecycle_event (app_id, event_type, respond_until, created_at) VALUES (?, 'OWNER_NOTIFIED', ?, ?)",
            appId,
            today.plusDays(respondInDays),
            kst(today.minusDays(notifiedDaysAgo)),
        )
        return appId
    }

    private fun stoppedApp(stoppedDaysAgo: Long): Long {
        val appId = insertApp(status = "STOPPED")
        insertEvent(appId, "STOPPED", today.minusDays(stoppedDaysAgo))
        return appId
    }

    /** 정리 배치가 [disposedDaysAgo]일 전에 비활성화한 앱. 백업 대상이 없어 백업 삭제일은 비활성일 + 90이다. */
    private fun disposedApp(disposedDaysAgo: Long): Long {
        val appId = insertApp(status = "DISPOSED")
        insertEvent(appId, "DISPOSED", today.minusDays(disposedDaysAgo))
        return appId
    }

    private fun insertEvent(
        appId: Long,
        type: String,
        on: LocalDate,
        actorId: Long? = null,
    ) {
        jdbcTemplate.update(
            "INSERT INTO lifecycle_event (app_id, event_type, actor_id, created_at) VALUES (?, ?::lifecycle_event_type, ?, ?)",
            appId,
            type,
            actorId,
            kst(on),
        )
    }

    /** 중단된 앱은 중단 전에 마지막으로 접속했습니다. 중단 중의 사용 일시(확인용 배포)는 삭제 예정일을 미룹니다(S15P31A406-399). */
    private fun insertApp(
        status: String = "DEVELOPING",
        lastAccessDaysAgo: Long = if (status in setOf("STOPPED", "ARCHIVED")) 99 else 1,
    ): Long {
        appSeq += 1
        val name = "app-$appSeq"
        return insertReturningId(
            "INSERT INTO app (name, type, category, owner_id, template_id, status, domain, develop_image_name, " +
                "last_accessed_at, created_at) " +
                "VALUES (?, 'FE_BE', 'DASHBOARD', ?, ?, ?::app_status, ?, 'img:dev', ?, ?) RETURNING app_id",
            name,
            ownerId,
            templateId,
            status,
            name,
            kst(today.minusDays(lastAccessDaysAgo)),
            kst(today.minusDays(100)),
        )
    }

    private fun kst(date: LocalDate): OffsetDateTime = date.atTime(10, 0).atOffset(ZoneOffset.ofHours(9))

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
}
