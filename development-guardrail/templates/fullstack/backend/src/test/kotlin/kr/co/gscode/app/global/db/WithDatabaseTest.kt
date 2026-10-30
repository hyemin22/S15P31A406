package kr.co.gscode.app.global.db

import kr.co.gscode.app.Application
import org.junit.jupiter.api.Test
import org.springframework.boot.SpringApplication
import org.springframework.jdbc.core.JdbcTemplate
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import kotlin.test.assertEquals

/**
 * 앱 DB를 켠 앱은 AWS JDBC Wrapper로 접속해 뜨고, 기동 때 마이그레이션하지 않습니다. Docker가 없으면 건너뜁니다.
 * DB 사용 여부는 앱이 뜨기 전에 정하므로, pod처럼 접속 정보를 시작할 때 넘깁니다(`@DynamicPropertySource`는 그 뒤에 들어옴).
 */
@Testcontainers(disabledWithoutDocker = true)
class WithDatabaseTest {
    companion object {
        @Container
        @JvmStatic
        val postgres = PostgreSQLContainer("postgres:16-alpine")
    }

    @Test
    fun `DB 접속 정보가 있으면 DB에 붙어 뜨고 기동 때 마이그레이션하지 않는다`() {
        SpringApplication
            .run(
                Application::class.java,
                "--server.port=0",
                "--spring.datasource.url=jdbc:aws-wrapper:postgresql://${postgres.host}:${postgres.firstMappedPort}/${postgres.databaseName}?wrapperPlugins=",
                "--spring.datasource.username=${postgres.username}",
                "--spring.datasource.password=${postgres.password}",
            ).use { context ->
                val jdbc = context.getBean(JdbcTemplate::class.java)
                assertEquals(1, jdbc.queryForObject("SELECT 1", Int::class.java))
                val history = "SELECT count(*) FROM pg_tables WHERE tablename = 'flyway_schema_history'"
                assertEquals(0, jdbc.queryForObject(history, Int::class.java))
            }
    }
}
