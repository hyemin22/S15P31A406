package kr.co.gscode.probe

import com.zaxxer.hikari.HikariDataSource
import jakarta.persistence.EntityManagerFactory
import kr.co.gscode.app.global.db.MigrateOnly
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.springframework.boot.SpringApplication
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.WebApplicationType
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.jdbc.core.JdbcTemplate
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@SpringBootConfiguration(proxyBeanMethods = false)
@EnableAutoConfiguration
class ProbeApplication

@Timeout(120)
class PgliteProbeTest {
    @Test
    fun `JDBC transactions persist across restart and project data stays isolated`() {
        val project = dataDirectory()
        Server(project).use { server ->
            server.connect().use { connection ->
                println("PROBE PostgreSQL: ${connection.metaData.databaseProductVersion}")
                connection.execute("CREATE TABLE probe_item (id BIGSERIAL PRIMARY KEY, name TEXT NOT NULL, payload JSONB)")
                connection.prepareStatement("INSERT INTO probe_item(name, payload) VALUES (?, ?::jsonb)").use { statement ->
                    statement.setString(1, "보존할 데이터")
                    statement.setString(2, "{\"enabled\":true}")
                    assertEquals(1, statement.executeUpdate())
                }
                connection.autoCommit = false
                connection.execute("INSERT INTO probe_item(name) VALUES ('rollback')")
                connection.rollback()
                connection.execute("INSERT INTO probe_item(name) VALUES ('commit')")
                connection.commit()
                assertFailsWith<SQLException> { connection.execute("SELECT * FROM missing_table") }
                connection.rollback()
                connection.autoCommit = true
                assertEquals(2, connection.scalar("SELECT count(*) FROM probe_item"))
                assertEquals(1, connection.scalar("SELECT count(*) FROM probe_item WHERE payload->>'enabled' = 'true'"))
                // 한 물리 연결 정책을 실제 소켓에서도 강제한다.
                assertFailsWith<SQLException> { server.connect().close() }
                assertEquals(1, connection.scalar("SELECT 1"))
            }
        }
        Server(project).use { server ->
            server.connect().use { connection ->
                assertEquals(2, connection.scalar("SELECT count(*) FROM probe_item"))
            }
        }
        Server(dataDirectory()).use { server ->
            server.connect().use { connection ->
                assertEquals(0, connection.scalar("SELECT count(*) FROM pg_tables WHERE tablename = 'probe_item'"))
            }
        }
        println("PROBE JDBC / commit / rollback / SQL error recovery / persistence / project isolation: PASS")
    }

    @Test
    fun `Spring template driver pool and Hibernate work with Flyway disabled as in normal app startup`() {
        Server(dataDirectory()).use { server ->
            server.connect().use { connection ->
                connection.execute("CREATE TABLE sample_item (id BIGSERIAL PRIMARY KEY, name TEXT NOT NULL)")
                connection.execute("INSERT INTO sample_item(name) VALUES ('fixture')")
            }
            val application = SpringApplication(ProbeApplication::class.java)
            application.setWebApplicationType(WebApplicationType.NONE)
            application
                .run(
                    "--spring.datasource.url=jdbc:aws-wrapper:postgresql://${server.address}/postgres?wrapperPlugins=&sslmode=disable&prepareThreshold=0&connectTimeout=5&socketTimeout=10",
                    "--spring.datasource.driver-class-name=software.amazon.jdbc.Driver",
                    "--spring.datasource.username=postgres",
                    "--spring.datasource.password=postgres",
                    "--spring.datasource.hikari.maximum-pool-size=1",
                    "--spring.datasource.hikari.minimum-idle=1",
                    "--spring.datasource.hikari.connection-timeout=1000",
                    "--spring.datasource.hikari.connection-init-sql=DISCARD ALL",
                    "--spring.jpa.hibernate.ddl-auto=none",
                    "--spring.jpa.open-in-view=false",
                    "--spring.flyway.enabled=false",
                    "--spring.flyway.clean-disabled=true",
                    "--spring.main.banner-mode=off",
                ).use { context ->
                    val dataSource = context.getBean(DataSource::class.java)
                    assertTrue(dataSource is HikariDataSource)
                    assertEquals(1, dataSource.maximumPoolSize)
                    val jdbc = JdbcTemplate(dataSource)
                    assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM sample_item", Int::class.java))
                    assertEquals(
                        0,
                        jdbc.queryForObject("SELECT count(*) FROM pg_tables WHERE tablename = 'flyway_schema_history'", Int::class.java),
                    )
                    context.getBean(EntityManagerFactory::class.java).createEntityManager().use { entityManager ->
                        entityManager.transaction.begin()
                        entityManager.createNativeQuery("INSERT INTO sample_item(name) VALUES ('jpa rollback')").executeUpdate()
                        entityManager.transaction.rollback()
                    }
                    assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM sample_item", Int::class.java))
                    dataSource.connection.use { held ->
                        assertEquals(1, held.scalar("SELECT 1"))
                        assertFailsWith<SQLException> { dataSource.connection.close() }
                    }
                    assertEquals(1, jdbc.queryForObject("SELECT 1", Int::class.java))
                }
        }
        println("PROBE Boot / AWS JDBC Wrapper / Hikari(1) / Hibernate rollback / no implicit migration: PASS")
    }

    @Test
    fun `template migrate only works with local session lock setting`() {
        Server(dataDirectory()).use { server ->
            assertEquals(0, migrate(server, "ok"), "Actual template MigrateOnly compatibility")
            assertEquals(0, migrate(server, "ok"), "Migration rerun must be idempotent")
            server.connect().use { connection ->
                assertEquals(1, connection.scalar("SELECT count(*) FROM sample_item"))
                assertEquals(2, connection.scalar("SELECT count(*) FROM flyway_schema_history WHERE success"))
            }
        }
        println("PROBE actual template MigrateOnly / session lock / V1+V2 / rerun: PASS")
    }

    @Test
    fun `failed grouped migration rolls back DDL and can be retried`() {
        Server(dataDirectory()).use { server ->
            assertEquals(1, migrate(server, "broken"), "Broken fixture must fail")
            server.connect().use { connection ->
                assertEquals(0, connection.scalar("SELECT count(*) FROM pg_tables WHERE tablename = 'sample_item'"))
                assertEquals(0, connection.scalar("SELECT count(*) FROM flyway_schema_history"))
            }
            assertEquals(0, migrate(server, "ok"))
            server.connect().use { connection ->
                assertEquals(1, connection.scalar("SELECT count(*) FROM sample_item"))
                assertEquals(2, connection.scalar("SELECT count(*) FROM flyway_schema_history WHERE success"))
            }
        }
        println("PROBE Flyway grouped failure / DDL rollback / successful retry: PASS")
    }

    private fun migrate(
        server: Server,
        fixture: String,
    ): Int =
        MigrateOnly.run(
            arrayOf(
                "--spring.datasource.url=jdbc:aws-wrapper:postgresql://${server.address}/postgres?wrapperPlugins=&sslmode=disable&prepareThreshold=0&connectTimeout=3&socketTimeout=3",
                "--spring.datasource.driver-class-name=software.amazon.jdbc.Driver",
                "--spring.datasource.username=postgres",
                "--spring.datasource.password=postgres",
                "--spring.datasource.hikari.connection-timeout=1000",
                "--spring.datasource.hikari.connection-init-sql=DISCARD ALL",
                "--spring.flyway.locations=classpath:db/test-migration/$fixture",
                "--spring.flyway.group=true",
                "--spring.flyway.lock-retry-count=0",
                "--spring.flyway.postgresql.transactional-lock=false",
                "--spring.flyway.clean-disabled=true",
                "--spring.main.banner-mode=off",
            ),
        )

    @Test
    fun `multiplexed connections share session settings so multiple clients are not enabled`() {
        Server(dataDirectory(), 2).use { server ->
            server.connect().use { first ->
                server.connect().use { second ->
                    first.execute("SET application_name = 'first-session'")
                    second.createStatement().use { statement ->
                        statement.executeQuery("SHOW application_name").use { rows ->
                            assertTrue(rows.next())
                            // 제약을 기록하는 테스트: 별도 JDBC 연결도 같은 백엔드 세션을 사용한다.
                            assertEquals("first-session", rows.getString(1))
                        }
                    }
                }
            }
        }
        println("PROBE LIMITATION: separate JDBC clients share backend session state; keep socket and Hikari limits at 1")
    }

    private fun dataDirectory(): Path = Path.of("build", "probe-data", UUID.randomUUID().toString()).toAbsolutePath()

    private fun Connection.execute(sql: String) {
        createStatement().use { it.execute(sql) }
    }

    private fun Connection.scalar(sql: String): Int =
        createStatement().use { statement ->
            statement.executeQuery(sql).use { rows ->
                assertTrue(rows.next())
                rows.getInt(1)
            }
        }

    private class Server(
        directory: Path,
        maxConnections: Int = 1,
    ) : AutoCloseable {
        private val process =
            ProcessBuilder("node", "server.mjs", directory.toString(), maxConnections.toString())
                .redirectError(ProcessBuilder.Redirect.INHERIT)
                .start()
        private val output = process.inputStream.bufferedReader()
        private val watchdog =
            Executors.newSingleThreadScheduledExecutor { task ->
                Thread(task, "pglite-probe-watchdog").apply {
                    isDaemon =
                        true
                }
            }
        private val deadline = watchdog.schedule({ process.destroyForcibly() }, 60, TimeUnit.SECONDS)
        val address: String

        init {
            try {
                val ready = CompletableFuture.supplyAsync { output.readLine() }.get(40, TimeUnit.SECONDS)
                check(ready != null && ready.startsWith("READY 127.0.0.1:")) { "PGlite failed to start: $ready" }
                address = ready.removePrefix("READY ")
            } catch (error: Exception) {
                process.destroyForcibly().waitFor(5, TimeUnit.SECONDS)
                watchdog.shutdownNow()
                output.close()
                throw error
            }
        }

        fun connect(): Connection =
            DriverManager.getConnection(
                "jdbc:postgresql://$address/postgres?sslmode=disable&prepareThreshold=0&connectTimeout=5&socketTimeout=10",
                "postgres",
                "postgres",
            )

        override fun close() {
            try {
                process.outputStream.bufferedWriter().use { input ->
                    input.write("stop\n")
                    input.flush()
                }
                assertTrue(process.waitFor(15, TimeUnit.SECONDS), "PGlite close timed out")
                assertEquals(0, process.exitValue())
                assertEquals("CLOSED", output.readLine())
            } finally {
                deadline.cancel(false)
                watchdog.shutdownNow()
                if (process.isAlive) process.destroyForcibly().waitFor(5, TimeUnit.SECONDS)
                output.close()
                assertFalse(process.isAlive, "Probe child process is still running")
            }
        }
    }
}
