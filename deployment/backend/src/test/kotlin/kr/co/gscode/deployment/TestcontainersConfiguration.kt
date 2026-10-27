package kr.co.gscode.deployment

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import org.testcontainers.utility.MountableFile

@TestConfiguration(proxyBeanMethods = false)
class TestcontainersConfiguration {
    /** 로컬 compose.yaml과 같은 방식으로, 컨테이너를 처음 만들 때 공통 스키마 원본(db/schema.sql)을 실행합니다. */
    @Bean
    @ServiceConnection
    fun postgresContainer(): PostgreSQLContainer =
        PostgreSQLContainer(DockerImageName.parse("postgres:16-alpine"))
            .withCopyFileToContainer(
                MountableFile.forClasspathResource("db/schema.sql"),
                "/docker-entrypoint-initdb.d/01-schema.sql",
            )
}
