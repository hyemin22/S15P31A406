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
        PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:0.8.1-pg16").asCompatibleSubstituteFor("postgres"))
            // glibc의 en_US 정렬은 한글을 가나다순으로 놓지 않아, compose와 같이 코드 순서(C.UTF-8)로 초기화합니다.
            .withEnv("POSTGRES_INITDB_ARGS", "--locale=C.UTF-8")
            .withCopyFileToContainer(
                MountableFile.forClasspathResource("db/schema.sql"),
                "/docker-entrypoint-initdb.d/01-schema.sql",
            )
}
