plugins {
    kotlin("jvm")
}

dependencies {
    testImplementation(platform("org.springframework.boot:spring-boot-dependencies:4.1.1"))
    testImplementation("org.springframework.boot:spring-boot-starter-data-jpa")
    testImplementation("org.springframework.boot:spring-boot-starter-flyway")
    testImplementation("org.flywaydb:flyway-database-postgresql")
    testImplementation("software.amazon.jdbc:aws-advanced-jdbc-wrapper:4.5.0")
    testImplementation("org.postgresql:postgresql")
    testImplementation("org.jetbrains.kotlin:kotlin-reflect")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

sourceSets.test {
    resources.srcDir("../../development-guardrail/templates/fullstack/backend/src/test/resources")
    kotlin.srcDir("../../development-guardrail/templates/fullstack/backend/src/main/kotlin")
    kotlin.include("kr/co/gscode/probe/**", "kr/co/gscode/app/global/db/MigrateOnly.kt")
}

tasks.test {
    workingDir(projectDir)
    maxParallelForks = 1
    outputs.upToDateWhen { false }
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
    }
}
