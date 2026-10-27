package kr.co.gscode.deployment

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** 공통 스키마 원본(db/schema.sql)이 테스트 DB에 적용되었는지, 등록·심사 기능이 기대는 제약이 동작하는지 확인합니다. */
@IntegrationTest
@Transactional
class SchemaTest(
    @Autowired private val jdbcTemplate: JdbcTemplate,
) {
    @Test
    fun `schema_sql의 테이블이 모두 만들어진다`() {
        val tables =
            jdbcTemplate.queryForList(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public' ORDER BY table_name",
                String::class.java,
            )

        assertEquals(
            listOf(
                "agent_client_connection",
                "app",
                "app_daily_access",
                "app_data_source",
                "app_favorite",
                "app_health",
                "data_source",
                "lifecycle_event",
                "member",
                "notification",
                "publish_request",
                "publish_request_data_source",
                "template",
            ),
            tables,
        )
    }

    @Test
    fun `쓰고 있는 도메인은 중복될 수 없고, 폐기된 앱의 도메인은 다시 쓸 수 있다`() {
        val memberId = insertMember()
        val templateId = insertTemplate()
        insertApp("첫 앱", "sales", "DISPOSED", memberId, templateId)

        insertApp("새 앱", "sales", "DEVELOPING", memberId, templateId)

        assertFailsWith<DataIntegrityViolationException> {
            insertApp("다른 앱", "sales", "DEVELOPING", memberId, templateId)
        }
    }

    @Test
    fun `앱마다 승인 대기 요청은 하나뿐이고, 끝난 요청은 몇 개든 둘 수 있다`() {
        val memberId = insertMember()
        val appId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain)
                VALUES ('심사 앱', 'FE_ONLY', 'DASHBOARD', $memberId, ${insertTemplate()}, 'review-app') RETURNING app_id
                """.trimIndent(),
            )
        insertPublishRequest(appId, memberId, "REJECTED")
        insertPublishRequest(appId, memberId, "CANCELED")
        insertPublishRequest(appId, memberId, "PENDING")

        assertFailsWith<DataIntegrityViolationException> {
            insertPublishRequest(appId, memberId, "PENDING")
        }
    }

    private fun insertPublishRequest(
        appId: Long,
        requesterId: Long,
        status: String,
    ) {
        jdbcTemplate.update(
            """
            INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status)
            VALUES (?, ?, 'test/review-app:1.0.0', '테스트', ?::publish_request_status)
            """.trimIndent(),
            appId,
            requesterId,
            status,
        )
    }

    private fun insertMember(): Long =
        queryForId(
            """
            INSERT INTO member (name, sso_subject, employee_no, email)
            VALUES ('테스트', 'schema-test', 'SCHEMA-1', 'schema@example.com') RETURNING member_id
            """.trimIndent(),
        )

    private fun insertTemplate(): Long =
        queryForId(
            "INSERT INTO template (name, repo_url) VALUES ('schema-test', 'test/schema') RETURNING template_id",
        )

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))

    private fun insertApp(
        name: String,
        domain: String,
        status: String,
        memberId: Long,
        templateId: Long,
    ) {
        jdbcTemplate.update(
            """
            INSERT INTO app (name, type, category, owner_id, template_id, domain, status)
            VALUES (?, 'FE_ONLY', 'DASHBOARD', ?, ?, ?, ?::app_status)
            """.trimIndent(),
            name,
            memberId,
            templateId,
            domain,
            status,
        )
    }
}
