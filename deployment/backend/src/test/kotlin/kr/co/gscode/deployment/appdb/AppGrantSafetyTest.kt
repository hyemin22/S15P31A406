package kr.co.gscode.deployment.appdb

import kr.co.gscode.deployment.IntegrationTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@IntegrationTest
class AppGrantSafetyTest(
    @Autowired private val jdbc: JdbcTemplate,
    @Autowired private val coordinator: AppGrantCoordinator,
    @Autowired private val repository: AppDatabaseRepository,
) {
    private var app = 0L
    private var owner = 0L
    private var template = 0L

    @BeforeEach
    fun setup() {
        val key = "guard-" + UUID.randomUUID().toString().take(18)
        owner =
            checkNotNull(
                jdbc.queryForObject(
                    "INSERT INTO member(name,sso_subject,email,role) VALUES ('admin',?,'test@example.invalid','ADMIN') RETURNING member_id",
                    Long::class.java,
                    key,
                ),
            )
        template =
            checkNotNull(
                jdbc.queryForObject(
                    "INSERT INTO template(name,repo_url) VALUES (?,'templates/test') RETURNING template_id",
                    Long::class.java,
                    key,
                ),
            )
        app =
            checkNotNull(
                jdbc.queryForObject(
                    "INSERT INTO app(name,domain,type,category,status,owner_id,template_id) VALUES (?,?,'FE_BE','ETC','OPERATING',?,?) RETURNING app_id",
                    Long::class.java,
                    key,
                    key,
                    owner,
                    template,
                ),
            )
    }

    @AfterEach
    fun cleanup() {
        jdbc.update("DELETE FROM app_database WHERE app_id=?", app)
        jdbc.update("DELETE FROM app_db_recovery WHERE app_id=?", app)
        jdbc.execute("TRUNCATE lifecycle_event")
        jdbc.update("DELETE FROM notification WHERE recipient_id=?", owner)
        jdbc.update("DELETE FROM publish_request WHERE app_id=?", app)
        jdbc.update("DELETE FROM app WHERE app_id=?", app)
        jdbc.update("DELETE FROM template WHERE template_id=?", template)
        jdbc.update("DELETE FROM member WHERE member_id=?", owner)
    }

    @Test
    fun `중단·삭제·정리 중인 앱은 권한을 다시 만들지 않는다`() {
        var calls = 0
        for (status in listOf("STOPPED", "DISPOSED")) {
            jdbc.update("UPDATE app SET status=?::app_status WHERE app_id=?", status, app)
            coordinator.sync(app) { calls++ }
        }
        jdbc.update("UPDATE app SET status='OPERATING' WHERE app_id=?", app)
        jdbc.update("INSERT INTO lifecycle_event(app_id,event_type) VALUES (?,'STOP_STARTED')", app)
        coordinator.sync(app) { calls++ }
        assertEquals(0, calls)
    }

    @Test
    fun `상태 확인과 권한 변경 사이에 중단이 끼어들지 못한다`() {
        val pool = Executors.newSingleThreadExecutor()
        val entered = CountDownLatch(1)
        var applied = false
        try {
            checkNotNull(jdbc.dataSource).connection.use { connection ->
                connection.autoCommit = false
                connection.prepareStatement("SELECT app_id FROM app WHERE app_id=? FOR UPDATE").use {
                    it.setLong(1, app)
                    it.executeQuery().close()
                }
                val future =
                    pool.submit {
                        entered.countDown()
                        coordinator.sync(app) { applied = true }
                    }
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                connection.prepareStatement("UPDATE app SET status='STOPPED' WHERE app_id=?").use {
                    it.setLong(1, app)
                    it.executeUpdate()
                }
                connection.commit()
                future.get(5, TimeUnit.SECONDS)
            }
            assertFalse(applied)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `이전 DB 하나의 정리가 실패해도 먼저 완료한 삭제 기록을 되돌리지 않는다`() {
        val provider = mock(AppDatabaseService::class.java)
        given(provider.isEnabled).willReturn(true)
        val first =
            jdbc.queryForObject(
                "INSERT INTO app_database(app_id,env,status) VALUES (?,'PROD','RETIRED') RETURNING app_database_id",
                Long::class.java,
                app,
            )!!
        val second =
            jdbc.queryForObject(
                "INSERT INTO app_database(app_id,env,status) VALUES (?,'PROD','RETIRED') RETURNING app_database_id",
                Long::class.java,
                app,
            )!!
        doAnswer {
            jdbc.update(
                "UPDATE app_database SET status='DROPPED',backup_key='verified-first.dump',dropped_at=now() WHERE app_database_id=?",
                first,
            )
            "verified-first.dump"
        }.`when`(provider).dropRetired(first)
        doThrow(IllegalStateException("backup failed")).`when`(provider).dropRetired(second)
        val recovery = AppDatabaseRecovery(provider, repository, coordinator, jdbc)
        try {
            recovery.recover()
            assertEquals(AppDatabaseStatus.DROPPED, repository.get(first).status)
            assertEquals("verified-first.dump", repository.get(first).backupKey)
            assertEquals(AppDatabaseStatus.RETIRED, repository.get(second).status)
        } finally {
            recovery.close()
        }
    }

    @Test
    fun `공개 전환 잠금 해제 단계에 멈춰도 관리자는 한 번 알림을 받는다`() {
        val provider = mock(AppDatabaseService::class.java)
        given(provider.isEnabled).willReturn(true)
        repository.requestUnlock(app)
        jdbc.update(
            "INSERT INTO publish_request(app_id,requester_id,image_name,change_log,status,promotion_step,promotion_step_at) " +
                "VALUES (?,?,'test:1','test','PROMOTING','UNLOCK_WRITES',now()-interval '2 minutes')",
            app,
            owner,
        )
        val recovery = AppDatabaseRecovery(provider, repository, coordinator, jdbc)
        try {
            recovery.recover()
            recovery.recover()
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM notification WHERE recipient_id=?", Int::class.java, owner))
            org.mockito.Mockito
                .verify(provider, org.mockito.Mockito.never())
                .unlockWrites(app)
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM app_db_recovery WHERE app_id=?", Int::class.java, app))
        } finally {
            recovery.close()
        }
    }

    @Test
    fun `쓰기 잠금 해제 실패는 새 복구기에서도 재시도하고 관리자에게 한 번 알린다`() {
        val provider = mock(AppDatabaseService::class.java)
        given(provider.isEnabled).willReturn(true)
        doThrow(IllegalStateException("DB unavailable")).`when`(provider).unlockWrites(app)
        repository.requestUnlock(app)
        val recovery = AppDatabaseRecovery(provider, repository, coordinator, jdbc)
        try {
            recovery.recover()
            recovery.recover()
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM app_db_recovery WHERE app_id=?", Int::class.java, app))
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM notification WHERE recipient_id=?", Int::class.java, owner))
            doAnswer {
                repository.completeUnlock(app)
                null
            }.`when`(provider).unlockWrites(app)
            val restarted = AppDatabaseRecovery(provider, repository, coordinator, jdbc)
            try {
                restarted.recover()
            } finally {
                restarted.close()
            }
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM app_db_recovery WHERE app_id=?", Int::class.java, app))
        } finally {
            recovery.close()
        }
    }
}
