plugins {
    kotlin("jvm")
    kotlin("plugin.spring")
    id("org.springframework.boot")
    id("io.spring.dependency-management")
}

dependencies {
    implementation(project(":auth-token"))
    implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:3.1.1")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-security")
    // AI 코딩 도구의 MCP 연결을 브라우저 동의(OAuth 2.1 인가 코드 + PKCE)로 받는 인가 서버(ADR 0020)
    implementation("org.springframework.boot:spring-boot-starter-security-oauth2-authorization-server")
    implementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server")
    implementation("org.springframework.boot:spring-boot-starter-security-oauth2-client")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-data-redis")
    implementation("org.postgresql:postgresql")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("tools.jackson.module:jackson-module-kotlin")
    testImplementation("org.springframework.boot:spring-boot-starter-actuator-test")
    testImplementation("org.springframework.boot:spring-boot-starter-security-test")
    testImplementation("org.springframework.boot:spring-boot-starter-validation-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// 통합 테스트 DB는 공통 스키마 원본으로 만듭니다(ADR 0026). 테스트 리소스 db/schema.sql로 복사합니다.
tasks.named<org.gradle.language.jvm.tasks.ProcessResources>("processTestResources") {
    from(rootProject.file("docs/wiki/02-architecture/db-changes/0013-2026-10-29-member-profile-from-display-name.md")) { into("db") }
    from(rootProject.file("docs/wiki/02-architecture/db-changes/0022-2026-11-03-member-project-limit.md")) { into("db") }
    from(rootProject.file("common/db/schema.sql")) { into("db") }
}

// 로컬 개발(bootRun)에서만 API 문서(OpenAPI·Swagger UI)를 켭니다. 기본값은 꺼짐이고, 배포 이미지(java -jar)에는 적용되지 않습니다(S15P31A406-573).
tasks.named<org.springframework.boot.gradle.tasks.run.BootRun>("bootRun") {
    environment("SPRINGDOC_APIDOCS_ENABLED", System.getenv("SPRINGDOC_APIDOCS_ENABLED") ?: "true")
    environment("SPRINGDOC_SWAGGERUI_ENABLED", System.getenv("SPRINGDOC_SWAGGERUI_ENABLED") ?: "true")
}
