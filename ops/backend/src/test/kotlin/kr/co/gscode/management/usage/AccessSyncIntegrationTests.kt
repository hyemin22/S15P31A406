package kr.co.gscode.management.usage

import kr.co.gscode.management.OpsIntegrationTest
import kr.co.gscode.management.app.repository.AppRepository
import kr.co.gscode.management.member.repository.MemberRepository
import kr.co.gscode.management.notification.service.NotificationSender
import kr.co.gscode.management.usage.client.AccessEventClient
import kr.co.gscode.management.usage.domain.AccessSyncResult
import kr.co.gscode.management.usage.service.AccessSyncService
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDate
import java.time.OffsetDateTime
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 접속 반영과 수집 공백일(기능 명세서 9.2.1)을 실제 PostgreSQL과 가짜 접속 이벤트로 검증합니다.
 * 서비스는 테스트마다 가짜 접속 이벤트 클라이언트를 넣어 직접 만듭니다.
 */
class AccessSyncIntegrationTests : OpsIntegrationTest() {
    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    lateinit var appRepository: AppRepository

    @Autowired
    lateinit var memberRepository: MemberRepository

    @Autowired
    lateinit var notificationSender: NotificationSender

    @Autowired
    lateinit var transactionTemplate: TransactionTemplate

    @Autowired
    lateinit var beanService: AccessSyncService

    private val today = LocalDate.parse("2026-10-22")
    private val yesterdayNoon = OffsetDateTime.parse("2026-10-21T12:00:00+09:00")
    private var adminId = 0L
    private var reviewerId = 0L
    private var ownerId = 0L
    private var templateId = 0L

    @BeforeEach
    fun setUp() {
        jdbcTemplate.execute("TRUNCATE app_health, lifecycle_event, notification, app, template, member RESTART IDENTITY CASCADE")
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
            val client = StubClient(lastAccess = listOf(never, older, newer, stopped).associateWith { yesterdayNoon })

            val result = service(client).sync(today)

            assertTrue(result.success)
            assertEquals(yesterdayNoon.toInstant(), lastAccessedAt(never)?.toInstant())
            assertEquals(yesterdayNoon.toInstant(), lastAccessedAt(older)?.toInstant())
            assertEquals(yesterdayNoon.plusHours(1).toInstant(), lastAccessedAt(newer)?.toInstant())
            assertEquals(null, lastAccessedAt(stopped))
        }

        @Test
        fun `오늘을 빼고 그 전 30일을 보고 관리자와 승인자는 접속에서 뺀다`() {
            val client = StubClient()

            service(client).sync(today)

            assertEquals(LocalDate.parse("2026-09-22") to LocalDate.parse("2026-10-21"), client.range)
            assertEquals(setOf(adminId, reviewerId), client.excluded)
        }

        @Test
        fun `접속이 0인 날을 수집 공백일로 돌려주고 자동 정리를 멈춘다`() {
            val visits = allDays().associateWith { 5L } - LocalDate.parse("2026-10-17") - LocalDate.parse("2026-10-18")
            val result = service(StubClient(dailyVisits = visits)).sync(today)

            assertEquals(listOf(LocalDate.parse("2026-10-17"), LocalDate.parse("2026-10-18")), result.gapDates)
            assertFalse(result.autoCleanupAllowed)
        }

        @Test
        fun `공백일이 없으면 자동 정리를 진행한다`() {
            val result = service(StubClient(dailyVisits = allDays().associateWith { 5L })).sync(today)

            assertEquals(AccessSyncResult(success = true, gapDates = emptyList()), result)
            assertTrue(result.autoCleanupAllowed)
        }

        @Test
        fun `조회에 실패하면 예외 없이 실패를 돌려주고 관리자에게 알린다`() {
            val appId = insertApp("app", lastAccessedAt = null)

            val result = service(StubClient(lastAccess = mapOf(appId to yesterdayNoon), failOnDaily = true)).sync(today)

            assertEquals(AccessSyncResult(success = false, gapDates = emptyList()), result)
            assertFalse(result.autoCleanupAllowed)
            assertEquals(listOf(adminId to "[접속 반영 실패]"), notifications())
        }
    }

    @Test
    fun `수집 경로가 생기기 전 가짜 클라이언트로는 30일이 모두 공백일이라 자동 정리를 멈춘다`() {
        val result = beanService.sync(today)

        assertTrue(result.success)
        assertEquals(30, result.gapDates.size)
        assertFalse(result.autoCleanupAllowed)
    }

    private fun service(client: AccessEventClient) =
        AccessSyncService(client, appRepository, memberRepository, notificationSender, transactionTemplate)

    private fun allDays(): List<LocalDate> = (1L..30L).map { today.minusDays(it) }

    /** 정해 둔 값을 돌려주고, 받은 조회 범위와 제외 회원을 기억하는 가짜 클라이언트 */
    private class StubClient(
        private val lastAccess: Map<Long, OffsetDateTime> = emptyMap(),
        private val dailyVisits: Map<LocalDate, Long> = emptyMap(),
        private val failOnDaily: Boolean = false,
    ) : AccessEventClient {
        var range: Pair<LocalDate, LocalDate>? = null
        var excluded: Set<Long> = emptySet()

        override fun lastAccessByApp(
            from: LocalDate,
            to: LocalDate,
            excludedMemberIds: Set<Long>,
        ): Map<Long, OffsetDateTime> {
            range = from to to
            excluded = excludedMemberIds
            return lastAccess
        }

        override fun dailyVisitCounts(
            from: LocalDate,
            to: LocalDate,
            excludedMemberIds: Set<Long>,
        ): Map<LocalDate, Long> {
            check(!failOnDaily) { "ClickHouse 연결 실패" }
            return dailyVisits
        }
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
            "INSERT INTO member (name, sso_subject, employee_no, email, role) VALUES (?, ?, ?, ?, ?::member_role) RETURNING member_id",
            name,
            "sso-$name",
            "E-$name",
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
