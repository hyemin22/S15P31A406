package kr.co.gscode.app.global.db

import org.springframework.boot.EnvironmentPostProcessor
import org.springframework.boot.SpringApplication
import org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.MapPropertySource

/**
 * 앱 DB를 켜지 않은 앱은 DB 접속 정보(`spring.datasource.url`)를 받지 않습니다.
 * 그때 DataSource·JPA·Flyway 자동 구성을 꺼서 앱이 DB 없이 뜨게 합니다.
 */
class AppDatabaseEnvironment : EnvironmentPostProcessor {
    override fun postProcessEnvironment(
        environment: ConfigurableEnvironment,
        application: SpringApplication,
    ) {
        if (hasDatabase(environment)) return
        val excluded =
            listOfNotNull(
                environment.getProperty(EXCLUDE)?.takeIf { it.isNotBlank() },
                DB_AUTO_CONFIGURATIONS.joinToString(","),
            ).joinToString(",")
        environment.propertySources.addFirst(MapPropertySource(SOURCE, mapOf(EXCLUDE to excluded)))
    }

    companion object {
        private const val SOURCE = "gscodeNoAppDatabase"
        private const val EXCLUDE = "spring.autoconfigure.exclude"

        val DB_AUTO_CONFIGURATIONS =
            listOf(
                DataSourceAutoConfiguration::class.java.name,
                HibernateJpaAutoConfiguration::class.java.name,
                DataJpaRepositoriesAutoConfiguration::class.java.name,
                FlywayAutoConfiguration::class.java.name,
            )

        fun hasDatabase(environment: ConfigurableEnvironment): Boolean = !environment.getProperty("spring.datasource.url").isNullOrBlank()
    }
}
