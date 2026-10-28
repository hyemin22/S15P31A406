package kr.co.gscode.management.lifecycle

import kr.co.gscode.management.OpsIntegrationTest
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.service.OperationStarter
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import javax.sql.DataSource
import kotlin.test.assertEquals

/**
 * 정리 기록을 남기면 인증 서버에 앱 정보가 바뀌었다고 알리는지(`pg_notify('gscode_access_changed', 'apps')`) 확인합니다.
 * 인증 서버는 이 알림으로 앱 캐시를 지우고, 중지 진행 중인 앱의 주소를 바로 닫습니다(S15P31A406-237).
 */
class AccessCacheNotifyTests : OpsIntegrationTest() {
    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    lateinit var dataSource: DataSource

    @Autowired
    lateinit var operationStarter: OperationStarter

    private var appId = 0L
    private var adminId = 0L

    @BeforeEach
    fun setUp() {
        jdbcTemplate.execute("TRUNCATE lifecycle_event, app, template, member RESTART IDENTITY CASCADE")
        adminId =
            insertReturningId(
                "INSERT INTO member (name, sso_subject, employee_no, email, role) VALUES ('admin', 'sso-admin', 'E-admin', 'admin@example.com', 'ADMIN') RETURNING member_id",
            )
        val templateId =
            insertReturningId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
        appId =
            insertReturningId(
                "INSERT INTO app (name, type, category, owner_id, template_id, status, domain) " +
                    "VALUES ('app', 'FE_BE', 'DASHBOARD', $adminId, $templateId, 'OPERATING', 'app') RETURNING app_id",
            )
    }

    @Test
    fun `중지를 시작하면 커밋한 뒤 인증 서버에 앱 정보 변경을 알린다`() {
        dataSource.connection.use { listener ->
            listener.createStatement().use { it.execute("LISTEN gscode_access_changed") }
            operationStarter.start(appId, Operation.STOP, adminId, "미사용")

            assertEquals(listOf("apps"), notificationsOf(listener).distinct())
        }
    }

    /** PostgreSQL 드라이버는 실행 시에만 있으므로 알림 API(`PGConnection.getNotifications`)를 리플렉션으로 부릅니다. */
    private fun notificationsOf(connection: java.sql.Connection): List<String> {
        val pgConnection = Class.forName("org.postgresql.PGConnection")
        val notifications =
            pgConnection.getMethod("getNotifications", Int::class.javaPrimitiveType).invoke(connection.unwrap(pgConnection), 5_000)
                as Array<*>?
        return notifications.orEmpty().map { it!!.javaClass.getMethod("getParameter").invoke(it) as String }
    }

    private fun insertReturningId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))
}
