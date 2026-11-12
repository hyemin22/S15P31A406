plugins {
    kotlin("jvm")
    kotlin("plugin.spring")
    kotlin("plugin.jpa")
    id("org.springframework.boot")
    id("io.spring.dependency-management")
}

description = "GSCode 운영 관리 백엔드"

dependencies {
    implementation(project(":auth-token"))
    implementation(project(":rules"))
    implementation(project(":notification-webhook"))
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation(platform("software.amazon.awssdk:bom:2.57.1"))
    implementation("software.amazon.awssdk:s3") {
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    }
    implementation("software.amazon.awssdk:rds")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("tools.jackson.module:jackson-module-kotlin")
    implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:3.1.1")
    developmentOnly("org.springframework.boot:spring-boot-docker-compose")
    runtimeOnly("io.micrometer:micrometer-registry-prometheus")
    runtimeOnly("org.postgresql:postgresql")

    testImplementation(testFixtures(project(":auth-token")))
    testImplementation(testFixtures(project(":rules")))
    testImplementation("org.springframework.boot:spring-boot-starter-actuator-test")
    testImplementation("org.springframework.boot:spring-boot-starter-security-test")
    testImplementation("org.springframework.boot:spring-boot-starter-data-jpa-test")
    testImplementation("org.springframework.boot:spring-boot-starter-validation-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// bootRun은 로컬 개발용이라 공개키가 없으면 로컬 모드(X-Member-Id)로 뜨게 합니다. 배포 이미지(java -jar)에는 적용되지 않습니다.
// 로컬 개발(bootRun)에서만 API 문서(OpenAPI·Swagger UI)를 켭니다. 기본값은 꺼짐입니다(S15P31A406-573).
tasks.bootRun {
    environment("OPS_LOCAL_AUTH", System.getenv("OPS_LOCAL_AUTH") ?: "true")
    environment("SPRINGDOC_APIDOCS_ENABLED", System.getenv("SPRINGDOC_APIDOCS_ENABLED") ?: "true")
    environment("SPRINGDOC_SWAGGERUI_ENABLED", System.getenv("SPRINGDOC_SWAGGERUI_ENABLED") ?: "true")
}

allOpen {
    annotation("jakarta.persistence.Entity")
    annotation("jakarta.persistence.MappedSuperclass")
    annotation("jakarta.persistence.Embeddable")
}

// 통합 테스트 DB는 공통 스키마 원본으로 만듭니다(ADR 0026). 테스트 리소스 db/schema.sql로 복사합니다.
tasks.named<ProcessResources>("processTestResources") {
    from(rootProject.file("common/db/schema.sql")) { into("db") }
}
