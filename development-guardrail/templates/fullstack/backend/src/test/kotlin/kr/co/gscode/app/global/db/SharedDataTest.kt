package kr.co.gscode.app.global.db

import kr.co.gscode.app.Application
import org.junit.jupiter.api.Test
import org.springframework.boot.SpringApplication
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 공용 데이터 DB 연결(ADR 0041)은 접속 정보가 있는 pod에서만 쓰는 읽기 전용 연결이고, 앱 DB(DataSource) 자동 구성을 건드리지 않습니다. Docker가 없으면 건너뜁니다.
 */
@Testcontainers(disabledWithoutDocker = true)
class SharedDataTest {
    companion object {
        @Container
        @JvmStatic
        val postgres = PostgreSQLContainer("postgres:16-alpine")
    }

    @Test
    fun `접속 정보가 없으면 쓸 수 없다고 알리고 앱은 그대로 뜬다`() {
        SpringApplication.run(Application::class.java, "--server.port=0").use { context ->
            val sharedData = context.getBean(SharedData::class.java)
            assertFalse(sharedData.isAvailable)
            assertFalse(sharedData.isSample)
            assertFailsWith<SharedDataUnavailableException> { sharedData.jdbcClient() }
        }
    }

    @Test
    fun `접속 정보가 있으면 앱 DB와 따로 공용 데이터 DB를 읽는다`() {
        val url = "jdbc:aws-wrapper:postgresql://${postgres.host}:${postgres.firstMappedPort}/${postgres.databaseName}?wrapperPlugins="
        SpringApplication
            .run(
                Application::class.java,
                "--server.port=0",
                "--spring.datasource.url=$url",
                "--spring.datasource.username=${postgres.username}",
                "--spring.datasource.password=${postgres.password}",
                "--gscode.shared-data.url=$url",
                "--gscode.shared-data.username=${postgres.username}",
                "--gscode.shared-data.password=${postgres.password}",
                // 확인용 배포는 개발용 샘플 DB를 같은 값으로 넣고 샘플이라고 알립니다(ADR 0054).
                "--gscode.shared-data.sample=true",
            ).use { context ->
                val sharedData = context.getBean(SharedData::class.java)
                assertTrue(sharedData.isAvailable)
                assertTrue(sharedData.isSample)
                assertEquals(
                    1,
                    sharedData
                        .jdbcClient()
                        .sql("SELECT 1")
                        .query(Int::class.java)
                        .single(),
                )
                // 읽기 전용 연결이라 권한이 있는 계정이어도 쓰지 못합니다.
                assertFailsWith<DataAccessException> {
                    sharedData.jdbcClient().sql("CREATE TABLE shared_write_test (id int)").update()
                }
                // 앱 DB의 DataSource 자동 구성은 그대로입니다.
                assertEquals(1, context.getBean(JdbcTemplate::class.java).queryForObject("SELECT 1", Int::class.java))
            }
    }
}
