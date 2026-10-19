package kr.co.gscode.deployment

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** db/schema.sql이 테스트 DB에 적용되었는지, 등록 기능이 기대는 제약이 동작하는지 확인합니다. */
@Import(TestcontainersConfiguration::class)
@SpringBootTest
@AutoConfigureMockMvc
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
                "app",
                "app_data_source",
                "data_source",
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
