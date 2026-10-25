package kr.co.gscode.management.lifecycle.backup

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import java.net.URLEncoder
import java.sql.Connection
import java.sql.DriverManager
import java.util.Properties

/** 폐기할 앱의 전용 테이블만 별도 공용 DB 연결의 한 트랜잭션에서 삭제한다. 플랫폼 메타데이터는 변경하지 않는다. */
@Component
@ConditionalOnProperty(prefix = "gscode.backup", name = ["shared-tables-mode"], havingValue = "jdbc")
class JdbcSharedAppTables(
    private val tables: SharedBackupTables,
    private val properties: BackupProperties,
) : SharedAppTables {
    override fun drop(appId: Long) {
        val targets = tables.find(appId).distinct().sortedBy { it.pattern }
        if (targets.isEmpty()) return
        require(properties.database.isNotBlank() && properties.username.isNotBlank()) { "공용 DB 삭제 접속 설정이 필요합니다" }
        require(properties.timeout.toMillis() in 1..Int.MAX_VALUE.toLong()) { "공용 DB 삭제 제한 시간이 올바르지 않습니다" }
        val database = URLEncoder.encode(properties.database, Charsets.UTF_8).replace("+", "%20")
        val credentials =
            Properties().apply {
                setProperty("user", properties.username)
                setProperty("password", properties.password)
                setProperty("sslmode", properties.sslMode)
                setProperty("connectTimeout", "10")
                setProperty("socketTimeout", (properties.timeout.seconds + 1).toString())
            }
        DriverManager.getConnection("jdbc:postgresql://${properties.host}:${properties.port}/$database", credentials).use { connection ->
            connection.autoCommit = false
            try {
                connection
                    .prepareStatement(
                        "SELECT set_config('statement_timeout', ?, true), set_config('lock_timeout', '10s', true)",
                    ).use {
                        it.setString(1, properties.timeout.toMillis().toString())
                        it.execute()
                    }
                // 잠금을 잡은 뒤 자식 테이블을 확인해 파티션 변경과 삭제가 겹치지 않게 한다.
                val existing = targets.filter { exists(connection, it) }
                if (existing.isNotEmpty()) {
                    connection.createStatement().use {
                        it.execute("LOCK TABLE ${existing.joinToString { table -> table.pattern }} IN ACCESS EXCLUSIVE MODE")
                    }
                }
                val descendants = existing.flatMap { descendants(connection, it) }
                tables.requireExclusive(appId, (targets + descendants).distinct())
                connection.createStatement().use {
                    // 한 문장에서 함께 삭제해 같은 앱의 테이블 사이 외래키는 삭제 순서에 영향받지 않는다.
                    it.execute("DROP TABLE IF EXISTS ${targets.joinToString { table -> table.pattern }} RESTRICT")
                }
                connection.commit()
            } catch (e: Exception) {
                try {
                    connection.rollback()
                } catch (rollback: Exception) {
                    e.addSuppressed(rollback)
                }
                throw e
            }
        }
    }

    private fun exists(
        connection: Connection,
        table: BackupTable,
    ): Boolean =
        connection.prepareStatement("SELECT relkind FROM pg_class WHERE oid = to_regclass(?)").use { statement ->
            statement.setString(1, table.pattern)
            statement.executeQuery().use { result ->
                if (!result.next()) return false
                check(result.getString(1) in setOf("r", "p")) { "일반 테이블 또는 파티션 테이블만 삭제할 수 있습니다" }
                true
            }
        }

    private fun descendants(
        connection: Connection,
        table: BackupTable,
    ): List<BackupTable> =
        connection
            .prepareStatement(
                """
                WITH RECURSIVE tree(oid) AS (
                  SELECT to_regclass(?)::oid
                  UNION
                  SELECT i.inhrelid FROM pg_inherits i JOIN tree t ON i.inhparent = t.oid
                )
                SELECT n.nspname, c.relname FROM tree
                JOIN pg_class c ON c.oid = tree.oid JOIN pg_namespace n ON n.oid = c.relnamespace
                """.trimIndent(),
            ).use { statement ->
                statement.setString(1, table.pattern)
                statement.executeQuery().use { result ->
                    buildList {
                        while (result.next()) add(BackupTable(result.getString(1), result.getString(2)))
                    }
                }
            }
}
