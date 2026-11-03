plugins {
    kotlin("jvm") version "2.3.21"
    kotlin("plugin.spring") version "2.3.21"
    id("org.springframework.boot") version "4.1.1"
    id("io.spring.dependency-management") version "1.1.7"
    id("org.jlleitschuh.gradle.ktlint") version "14.2.0"
}

group = "kr.co.gscode"
version = "0.0.1-SNAPSHOT"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    // 앱 전용 DB(ADR 0035). DB 설정(SPRING_DATASOURCE_URL)이 없으면 DB 자동 구성을 끄고 DB 없이 뜹니다.
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.flywaydb:flyway-database-postgresql")
    // 운영은 RDS IAM 인증(IAM 플러그인 + AWS SDK rds, 자격 증명은 pod의 Pod Identity), 로컬은 비밀번호로 접속합니다.
    implementation("software.amazon.jdbc:aws-advanced-jdbc-wrapper:4.5.0")
    runtimeOnly("org.postgresql:postgresql")
    implementation(platform("software.amazon.awssdk:bom:2.57.7"))
    runtimeOnly("software.amazon.awssdk:rds")
    // 회사 데이터의 Athena 테이블 조회와 오브젝트 스토리지(ADR 0043). 공개 승인된 공개 pod만 Pod Identity로 자격을 받습니다.
    implementation("software.amazon.awssdk:athena") {
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    }
    implementation("software.amazon.awssdk:s3") {
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    }
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("tools.jackson.module:jackson-module-kotlin")
    runtimeOnly("io.micrometer:micrometer-registry-prometheus")
    testImplementation("org.springframework.boot:spring-boot-starter-actuator-test")
    testImplementation("org.springframework.boot:spring-boot-starter-validation-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    compilerOptions {
        freeCompilerArgs.addAll("-Xjsr305=strict", "-Xannotation-default-target=param-property")
    }
}

ktlint {
    version = "1.5.0"
}

tasks.withType<Test> {
    useJUnitPlatform()
}
