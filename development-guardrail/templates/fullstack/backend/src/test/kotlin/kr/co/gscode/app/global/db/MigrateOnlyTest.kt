package kr.co.gscode.app.global.db

import org.junit.jupiter.api.Test
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.DriverManager
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 마이그레이션 전용 모드가 PostgreSQL 16에 Flyway만 돌리고 종료 코드를 돌려주는지 확인합니다. Docker가 없으면 건너뜁니다. */
@Testcontainers(disabledWithoutDocker = true)
class MigrateOnlyTest {
    companion object {
        @Container
        @JvmStatic
        val postgres = PostgreSQLContainer("postgres:16-alpine")
    }

    @Test
    fun `마이그레이션을 마치면 0으로 끝난다`() {
        val database = createDatabase("ok_db")

        assertEquals(0, MigrateOnly.run(args(database, "ok")))
        assertEquals(1, count(database, "SELECT count(*) FROM sample_item"))
        // 다시 돌리면 적용할 마이그레이션이 없어 아무것도 하지 않고 0으로 끝난다.
        assertEquals(0, MigrateOnly.run(args(database, "ok")))
    }

    @Test
    fun `하나라도 실패하면 1로 끝나고 앞의 마이그레이션도 되돌린다`() {
        val database = createDatabase("broken_db")

        assertEquals(1, MigrateOnly.run(args(database, "broken")))
        assertFalse(tableExists(database, "sample_item"))
    }

    @Test
    fun `DB 접속 정보가 없으면 1로 끝난다`() {
        assertEquals(1, MigrateOnly.run(arrayOf("--spring.flyway.locations=classpath:db/test-migration/ok")))
    }

    @Test
    fun `GSCODE_DB_MIGRATE_ONLY가 true일 때만 마이그레이션 전용 모드다`() {
        assertTrue(MigrateOnly.requested(mapOf(MigrateOnly.ENV to "true")))
        assertFalse(MigrateOnly.requested(mapOf(MigrateOnly.ENV to "false")))
        assertFalse(MigrateOnly.requested(emptyMap()))
    }

    private fun args(
        database: String,
        migrations: String,
    ) = arrayOf(
        // 로컬과 같은 방식: AWS JDBC Wrapper에 플러그인을 모두 끈 비밀번호 접속
        "--spring.datasource.url=jdbc:aws-wrapper:postgresql://${postgres.host}:${postgres.firstMappedPort}/$database?wrapperPlugins=",
        "--spring.datasource.username=${postgres.username}",
        "--spring.datasource.password=${postgres.password}",
        "--spring.flyway.locations=classpath:db/test-migration/$migrations",
    )

    private fun createDatabase(name: String): String {
        DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use {
            it.createStatement().execute("CREATE DATABASE $name")
        }
        return name
    }

    private fun jdbcUrl(database: String) = "jdbc:postgresql://${postgres.host}:${postgres.firstMappedPort}/$database"

    private fun count(
        database: String,
        sql: String,
    ): Int =
        DriverManager.getConnection(jdbcUrl(database), postgres.username, postgres.password).use {
            it.createStatement().executeQuery(sql).use { rs ->
                rs.next()
                rs.getInt(1)
            }
        }

    private fun tableExists(
        database: String,
        table: String,
    ): Boolean = count(database, "SELECT count(*) FROM pg_tables WHERE schemaname = 'public' AND tablename = '$table'") > 0
}
