package kr.co.gscode.management.lifecycle.backup

import kr.co.gscode.management.lifecycle.client.DeploymentRuntimeClient
import kr.co.gscode.management.lifecycle.client.FakeDeploymentRuntimeClient
import org.junit.jupiter.api.Test
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DriverManagerDataSource
import java.time.Clock
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class BackupConfigurationTest {
    private val runner = ApplicationContextRunner().withUserConfiguration(Config::class.java)

    @Test
    fun `app-db 모드는 실제 앱 DB 백업 하나만 등록하고 IAM 서명은 사용할 때까지 실행하지 않는다`() {
        runner.withPropertyValues("gscode.backup.mode=app-db").run { context ->
            assertNull(context.startupFailure)
            assertEquals(1, context.getBeansOfType(AppBackup::class.java).size)
            assertIs<AppDatabaseBackup>(context.getBean(AppBackup::class.java))
        }
    }

    @Test
    fun `기본 설정은 기존 가짜 백업만 등록한다`() {
        runner.run { context ->
            assertNull(context.startupFailure)
            assertEquals(1, context.getBeansOfType(AppBackup::class.java).size)
            assertIs<FakeAppBackup>(context.getBean(AppBackup::class.java))
            assertEquals(1, context.getBeansOfType(SharedAppTables::class.java).size)
            assertIs<FakeSharedAppTables>(context.getBean(SharedAppTables::class.java))
        }
    }

    @Test
    fun `shared-db를 명시하면 실제 백업만 등록하고 DB 설정을 바인딩한다`() {
        runner.withPropertyValues("gscode.backup.mode=shared-db", "gscode.backup.database=local_test").run { context ->
            assertNull(context.startupFailure)
            assertEquals(1, context.getBeansOfType(AppBackup::class.java).size)
            assertIs<SharedDatabaseAppBackup>(context.getBean(AppBackup::class.java))
            assertIs<FakeSharedAppTables>(context.getBean(SharedAppTables::class.java))
            assertEquals("local_test", context.getBean(BackupProperties::class.java).database)
        }
    }

    @Test
    fun `삭제를 명시한 경우에만 실제 삭제 빈을 등록하며 백업 모드는 독립적이다`() {
        runner.withPropertyValues("gscode.backup.shared-tables-mode=jdbc").run { context ->
            assertNull(context.startupFailure)
            assertEquals(1, context.getBeansOfType(SharedAppTables::class.java).size)
            assertIs<JdbcSharedAppTables>(context.getBean(SharedAppTables::class.java))
            assertIs<FakeAppBackup>(context.getBean(AppBackup::class.java))
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(BackupProperties::class)
    @Import(
        FakeAppBackup::class,
        SharedDatabaseAppBackup::class,
        AppDatabaseBackup::class,
        PgBackupProcess::class,
        SharedBackupTables::class,
        PostgresTableDump::class,
        S3BackupStore::class,
        FakeSharedAppTables::class,
        JdbcSharedAppTables::class,
    )
    class Config {
        @Bean
        fun runtime(): DeploymentRuntimeClient = FakeDeploymentRuntimeClient()

        @Bean
        fun clock(): Clock = Clock.systemUTC()

        @Bean
        fun jdbc(): JdbcClient = JdbcClient.create(DriverManagerDataSource())
    }
}
