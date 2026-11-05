package kr.co.gscode.management.usage

import kr.co.gscode.management.OpsIntegrationTest
import kr.co.gscode.management.app.repository.AppRepository
import kr.co.gscode.management.notification.service.NotificationSender
import kr.co.gscode.management.usage.domain.AccessSyncResult
import kr.co.gscode.management.usage.repository.AppDailyAccessRepository
import kr.co.gscode.management.usage.service.AccessSyncService
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 접속 반영과 수집 공백일, 오래된 접속 기록 삭제(기능 명세서 9.2.1)를 실제 PostgreSQL의 접속 기록 테이블로 검증합니다.
 * 조회·삭제 실패는 실패하는 저장소를 넣어 서비스를 직접 만들어 검증합니다.
 */
class AccessSyncIntegrationTests : OpsIntegrationTest() {
    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    lateinit var jdbcClient: JdbcClient

    @Autowired
    lateinit var appRepository: AppRepository

    @Autowired
    lateinit var notificationSender: NotificationSender

    @Autowired
    lateinit var transactionTemplate: TransactionTemplate

    @Autowired
    lateinit var accessSyncService: AccessSyncService

    private val today = LocalDate.parse("2026-10-22")
    private val yesterdayNoon = OffsetDateTime.parse("2026-10-21T12:00:00+09:00")
    private var adminId = 0L
    private var reviewerId = 0L
    private var ownerId = 0L
    private var templateId = 0L

    @BeforeEach
    fun setUp() {
        jdbcTemplate.execute("TRUNCATE access_collection_sample")
        jdbcTemplate.execute("INSERT INTO access_collection_sample VALUES ('2026-10-22 23:59:00+09', true)")

        jdbcTemplate.execute(
            "TRUNCATE app_health, lifecycle_event, notification, app_daily_access, app, template, member RESTART IDENTITY CASCADE",
        )
        adminId = insertMember("ADMIN", "admin")
        reviewerId = insertMember("REVIEWER", "reviewer")
        ownerId = insertMember("DEVELOPER", "owner")
        templateId =
            insertReturningId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
    }

    @Nested
    inner class Sync {
        @Test
        fun `가동 중인 앱의 마지막 접속을 더 늦은 시각일 때만 바꾼다`() {
            val never = insertApp("never", lastAccessedAt = null)
            val older = insertApp("older", lastAccessedAt = yesterdayNoon.minusDays(3))
            val newer = insertApp("newer", lastAccessedAt = yesterdayNoon.plusHours(1))
            val stopped = insertApp("stopped", status = "STOPPED", lastAccessedAt = null)
            listOf(never, older, newer, stopped).forEach { insertAccess(it, yesterdayNoon) }

            val result = accessSyncService.sync(today)

            assertTrue(result.success)
            assertEquals(yesterdayNoon.toInstant(), lastAccessedAt(never)?.toInstant())
            assertEquals(yesterdayNoon.toInstant(), lastAccessedAt(older)?.toInstant())
            assertEquals(yesterdayNoon.plusHours(1).toInstant(), lastAccessedAt(newer)?.toInstant())
            assertEquals(null, lastAccessedAt(stopped))
        }

        @Test
        fun `오늘을 빼고 그 전 30일에서 DEV·PROD를 합쳐 가장 늦은 접속을 쓴다`() {
            val appId = insertApp("app", lastAccessedAt = null)
            insertAccess(appId, yesterdayNoon.minusDays(1), env = "DEV")
            insertAccess(appId, yesterdayNoon, env = "PROD")
            insertAccess(appId, OffsetDateTime.parse("2026-10-22T00:10:00+09:00"))
            val outside = insertApp("outside", lastAccessedAt = null)
            insertAccess(outside, kst(today.minusDays(31)))

            accessSyncService.sync(today)

            assertEquals(yesterdayNoon.toInstant(), lastAccessedAt(appId)?.toInstant())
            assertEquals(null, lastAccessedAt(outside))
        }

        @Test
        fun `관리자와 승인자의 접속은 접속으로 보지 않는다`() {
            val appId = insertApp("app", lastAccessedAt = null)
            insertAccess(appId, yesterdayNoon.minusDays(2))
            insertAccess(appId, yesterdayNoon, memberId = adminId)
            insertAccess(appId, yesterdayNoon, memberId = reviewerId)

            accessSyncService.sync(today)

            assertEquals(yesterdayNoon.minusDays(2).toInstant(), lastAccessedAt(appId)?.toInstant())
        }

        @Test
        fun `실제 점검 실패일을 접속량과 별개로 돌려주고 자동 정리를 멈춘다`() {
            val appId = insertApp("app", lastAccessedAt = null)
            val gapDays = listOf(LocalDate.parse("2026-10-17"), LocalDate.parse("2026-10-18"))
            (allDays() - gapDays.toSet()).forEach { insertAccess(appId, kst(it)) }
            jdbcTemplate.execute(
                "INSERT INTO access_collection_sample SELECT x,true FROM generate_series('2026-09-21 00:00+09'::timestamptz,'2026-10-22 23:58+09'::timestamptz,interval '1 minute') x",
            )
            gapDays.forEach { jdbcTemplate.update("UPDATE access_collection_sample SET healthy=false WHERE checked_at = ?", kst(it)) }
            insertAccess(appId, kst(gapDays[1]), memberId = adminId)

            val result = accessSyncService.sync(today)

            assertEquals(gapDays, result.gapDates)
            assertFalse(result.autoCleanupAllowed)
        }

        @Test
        fun `공백일이 없으면 자동 정리를 진행한다`() {
            val appId = insertApp("app", lastAccessedAt = null)
            allDays().forEach { insertAccess(appId, kst(it)) }

            val result = accessSyncService.sync(today)

            assertEquals(AccessSyncResult(success = true, gapDates = emptyList()), result)
            assertTrue(result.autoCleanupAllowed)
        }

        @Test
        fun `접속 기록이 하나도 없어도 점검이 정상이면 자동 정리를 진행한다`() {
            val result = accessSyncService.sync(today)

            assertTrue(result.success)
            assertEquals(emptyList(), result.gapDates)
            assertTrue(result.autoCleanupAllowed)
        }

        @Test
        fun `조회에 실패하면 예외 없이 실패를 돌려주고 관리자에게 알린다`() {
            val failing =
                object : AppDailyAccessRepository(jdbcClient) {
                    override fun findCollectionGapDates(today: LocalDate): List<LocalDate> = error("DB 연결 실패")
                }

            val result = serviceWith(failing).sync(today)

            assertEquals(AccessSyncResult(success = false, gapDates = emptyList()), result)
            assertFalse(result.autoCleanupAllowed)
            assertEquals(listOf(adminId to "[접속 반영 실패]"), notifications())
        }
    }

    @Nested
    inner class DeleteExpired {
        @Test
        fun `접속 날짜가 오늘보다 100일 넘게 이전인 기록만 지운다`() {
            val appId = insertApp("app", lastAccessedAt = null)
            listOf(100L, 101L, 200L).forEach { insertAccess(appId, kst(today.minusDays(it))) }

            accessSyncService.deleteExpired(today)

            assertEquals(listOf(today.minusDays(100)), accessDates())
        }

        @Test
        fun `삭제에 실패해도 예외를 던지지 않는다`() {
            val failing =
                object : AppDailyAccessRepository(jdbcClient) {
                    override fun deleteBefore(before: LocalDate): Int = error("DB 연결 실패")
                }

            assertDoesNotThrow { serviceWith(failing).deleteExpired(today) }
        }
    }

    private fun serviceWith(repository: AppDailyAccessRepository) =
        AccessSyncService(repository, appRepository, notificationSender, transactionTemplate)

    private fun allDays(): List<LocalDate> = (1L..30L).map { today.minusDays(it) }

    private fun kst(date: LocalDate): OffsetDateTime = date.atTime(10, 0).atOffset(ZoneOffset.ofHours(9))

    /** 접속 기록을 남긴다. [at]은 KST 시각이고 그 날짜가 접속 날짜다. */
    private fun insertAccess(
        appId: Long,
        at: OffsetDateTime,
        memberId: Long = ownerId,
        env: String = "DEV",
    ) {
        jdbcTemplate.update(
            "INSERT INTO app_daily_access (app_id, env, member_id, access_date, last_accessed_at) VALUES (?, ?::app_env, ?, ?, ?)",
            appId,
            env,
            memberId,
            at.toLocalDate(),
            at,
        )
    }

    private fun accessDates(): List<LocalDate> =
        jdbcTemplate.query("SELECT access_date FROM app_daily_access ORDER BY access_date") { rs, _ ->
            rs.getObject(1, LocalDate::class.java)
        }

    private fun lastAccessedAt(appId: Long): OffsetDateTime? =
        jdbcTemplate.queryForObject("SELECT last_accessed_at FROM app WHERE app_id = ?", OffsetDateTime::class.java, appId)

    private fun notifications(): List<Pair<Long, String>> =
        jdbcTemplate.query("SELECT recipient_id, title FROM notification ORDER BY notification_id") { rs, _ ->
            rs.getLong("recipient_id") to rs.getString("title")
        }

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

    private fun insertApp(
        domain: String,
        status: String = "OPERATING",
        lastAccessedAt: OffsetDateTime?,
    ): Long =
        insertReturningId(
            "INSERT INTO app (name, type, category, owner_id, template_id, status, domain, last_accessed_at) " +
                "VALUES (?, 'FE_BE_DB', 'DASHBOARD', ?, ?, ?::app_status, ?, ?) RETURNING app_id",
            "앱-$domain",
            ownerId,
            templateId,
            status,
            domain,
            lastAccessedAt,
        )
}
