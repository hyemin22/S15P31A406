package kr.co.gscode.deployment

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.UncategorizedSQLException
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
                "access_collection_sample",
                "agent_client_connection",
                "app",
                "app_daily_access",
                "app_data_source",
                "app_database",
                "app_db_recovery",
                "app_favorite",
                "app_health",
                "app_rollback",
                "app_sql_audit",
                "data_source",
                "inquiry",
                "inquiry_attachment",
                "inquiry_reply",
                "lifecycle_event",
                "member",
                "notification",
                "publish_request",
                "publish_request_access_department",
                "publish_request_access_member",
                "publish_request_data_source",
                "rag_chunk",
                "template",
            ),
            tables,
        )
    }

    @Test
    fun `데이터 모양 원문과 형식은 함께 있거나 함께 없어야 한다`() {
        val insert =
            "INSERT INTO data_source (target, key, permission, display_name, data_schema, data_schema_format) " +
                "VALUES ('ATHENA_TABLE', ?, '{READ}', '판매', ?, ?::data_schema_format)"
        jdbcTemplate.update(insert, "sales.none", null, null)
        jdbcTemplate.update(insert, "sales.both", "{}", "OTHER")

        // 위반하면 트랜잭션이 중단되므로 경우마다 savepoint로 되돌립니다.
        listOf(arrayOf<Any?>("sales.schema", "{}", null), arrayOf<Any?>("sales.format", null, "JSON_SCHEMA")).forEach { args ->
            jdbcTemplate.execute("SAVEPOINT ck_data_schema")
            assertFailsWith<DataIntegrityViolationException> { jdbcTemplate.update(insert, *args) }
            jdbcTemplate.execute("ROLLBACK TO SAVEPOINT ck_data_schema")
        }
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

    @Test
    fun `앱 DB 전환 중인 요청이 있으면 새 승인 대기 요청을 넣을 수 없다`() {
        val memberId = insertMember()
        val appId = insertReviewApp(memberId)
        insertPromotion(appId, memberId, "PROMOTING", step = "CLONE", error = null)

        assertFailsWith<DataIntegrityViolationException> {
            insertPublishRequest(appId, memberId, "PENDING")
        }
    }

    @Test
    fun `전환 중은 단계를, 전환 실패는 단계와 실패 사유를 남기고, 다른 상태는 전환 칸을 비운다`() {
        val memberId = insertMember()
        val appId = insertReviewApp(memberId)
        insertPromotion(appId, memberId, "PROMOTION_FAILED", step = "MIGRATE", error = "마이그레이션 실패")

        assertRejected { insertPromotion(appId, memberId, "PROMOTING", step = null, error = null) }
        assertRejected { insertPromotion(appId, memberId, "PROMOTION_FAILED", step = "MIGRATE", error = null) }
        assertRejected { insertPromotion(appId, memberId, "CHANGE_REQUIRED", step = "MIGRATE", error = null) }
    }

    @Test
    fun `앱 DB 이름은 앱 ID와 행 ID로 정해지고, 앱·환경마다 사용 중인 DB는 하나뿐이다`() {
        val appId = insertReviewApp(insertMember())
        val (id, name) =
            checkNotNull(
                jdbcTemplate.queryForObject(
                    "INSERT INTO app_database (app_id, env, status) VALUES (?, 'PROD', 'ACTIVE') RETURNING app_database_id, name",
                    { rs, _ -> rs.getLong(1) to rs.getString(2) },
                    appId,
                ),
            )
        assertEquals("app_${appId}_$id", name)
        jdbcTemplate.update("INSERT INTO app_database (app_id, env, status) VALUES (?, 'PROD', 'CREATING')", appId)
        jdbcTemplate.update("INSERT INTO app_database (app_id, env, status) VALUES (?, 'DEV', 'ACTIVE')", appId)

        assertRejected { jdbcTemplate.update("INSERT INTO app_database (app_id, env, status) VALUES (?, 'PROD', 'ACTIVE')", appId) }
        // 지운 상태는 지운 일시가 있어야 합니다.
        assertRejected { jdbcTemplate.update("INSERT INTO app_database (app_id, env, status) VALUES (?, 'DEV', 'DROPPED')", appId) }
    }

    @Test
    fun `SQL 실행 기록은 고칠 수 없다`() {
        val memberId = insertMember()
        val appId = insertReviewApp(memberId)
        val databaseId = queryForId("INSERT INTO app_database (app_id, env) VALUES ($appId, 'DEV') RETURNING app_database_id")
        jdbcTemplate.update(
            """
            INSERT INTO app_sql_audit (app_id, env, app_database_id, member_id, account, statement, sqlstate)
            VALUES (?, 'DEV', ?, ?, 'RW', 'SELECT 1', '00000')
            """.trimIndent(),
            appId,
            databaseId,
            memberId,
        )

        assertFailsWith<UncategorizedSQLException> {
            jdbcTemplate.update("UPDATE app_sql_audit SET statement = 'SELECT 2'")
        }
    }

    /** 한 테스트 트랜잭션 안에서 실패를 여러 번 확인하려고, 실패한 문장만 SAVEPOINT로 되돌립니다. */
    private fun assertRejected(block: () -> Unit) {
        jdbcTemplate.execute("SAVEPOINT rejected")
        assertFailsWith<DataIntegrityViolationException> { block() }
        jdbcTemplate.execute("ROLLBACK TO SAVEPOINT rejected")
    }

    private fun insertReviewApp(memberId: Long): Long =
        queryForId(
            """
            INSERT INTO app (name, type, category, owner_id, template_id, domain)
            VALUES ('심사 앱', 'FE_BE', 'DASHBOARD', $memberId, ${insertTemplate()}, 'review-app') RETURNING app_id
            """.trimIndent(),
        )

    private fun insertPromotion(
        appId: Long,
        requesterId: Long,
        status: String,
        step: String?,
        error: String?,
    ) {
        jdbcTemplate.update(
            """
            INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status, promotion_step, promotion_step_at, promotion_error)
            VALUES (?, ?, 'test/review-app:1.0.0', '테스트', ?::publish_request_status, ?::promotion_step, CURRENT_TIMESTAMP, ?)
            """.trimIndent(),
            appId,
            requesterId,
            status,
            step,
            error,
        )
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
            INSERT INTO member (name, sso_subject, email)
            VALUES ('테스트', 'schema-test', 'schema@example.com') RETURNING member_id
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
