package kr.co.gscode.app.global.db

import org.flywaydb.core.Flyway
import org.slf4j.LoggerFactory
import org.springframework.boot.SpringApplication
import org.springframework.boot.WebApplicationType
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration
import org.springframework.context.annotation.Configuration

/**
 * 마이그레이션 전용 모드(ADR 0035 4). 배포 플랫폼의 마이그레이션 Job이 같은 이미지를 `GSCODE_DB_MIGRATE_ONLY=true`로 띄웁니다.
 * 웹 서버와 앱의 다른 빈(스케줄러, 현업자 환경 변수가 필요한 빈) 없이 DataSource와 Flyway만 띄워 마이그레이션하고 끝납니다.
 * 성공하면 종료 코드 0, 실패하면 1입니다. Flyway는 대기 중인 마이그레이션을 한 트랜잭션으로 묶어(group) 실패하면 모두 되돌립니다.
 */
object MigrateOnly {
    const val ENV = "GSCODE_DB_MIGRATE_ONLY"

    private val log = LoggerFactory.getLogger(MigrateOnly::class.java)

    fun requested(env: Map<String, String> = System.getenv()): Boolean = env[ENV].equals("true", ignoreCase = true)

    /** 마이그레이션하고 종료 코드를 돌려줍니다. 실패 원인은 Spring Boot가 이미 로그로 남깁니다. */
    fun run(args: Array<String>): Int {
        val application = SpringApplication(MigrationConfiguration::class.java)
        application.setWebApplicationType(WebApplicationType.NONE)
        return try {
            val context = application.run(*args, *OVERRIDES)
            val flyway = context.getBeanProvider(Flyway::class.java).ifAvailable
            val code = SpringApplication.exit(context)
            if (flyway == null) {
                log.error("DB 접속 정보(SPRING_DATASOURCE_URL)가 없어 마이그레이션하지 못했습니다.")
                1
            } else {
                log.info("마이그레이션을 마쳤습니다.")
                code
            }
        } catch (e: Exception) {
            log.error("마이그레이션에 실패했습니다. 원인은 위 로그에 있고, 이번에 적용하려던 마이그레이션은 하나도 남지 않습니다.")
            1
        }
    }

    // 앱 설정과 관계없이 Flyway를 켭니다. Flyway는 기록 표와 마이그레이션에 연결을 하나씩 쓸 수 있어 연결 둘을 둡니다(관리 계정 한도 4).
    private val OVERRIDES =
        arrayOf(
            "--spring.flyway.enabled=true",
            "--spring.datasource.hikari.maximum-pool-size=2",
            "--spring.datasource.hikari.minimum-idle=0",
        )

    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration(DataSourceAutoConfiguration::class, FlywayAutoConfiguration::class)
    class MigrationConfiguration
}
