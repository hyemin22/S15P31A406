import org.springframework.boot.gradle.plugin.SpringBootPlugin

// 개발 규칙 묶음(get_rules·get_rule이 돌려주는 규칙)의 파일 형식, 검증, S3 저장 형식을 배포·운영 모듈이 함께 씁니다.
// 배포 백엔드는 읽기만 하고, 운영 관리 백엔드는 새 묶음을 발행하고 현재 버전을 바꿉니다(ADR 0025).
// 실행 앱이 아닌 라이브러리라 Spring Boot 플러그인은 적용하지 않고, 버전만 Spring Boot BOM에 맞춥니다.
plugins {
    kotlin("jvm")
    `java-library`
    `java-test-fixtures`
    id("io.spring.dependency-management")
}

description = "GSCode 개발 규칙 묶음 공통 모듈"

dependencyManagement {
    imports {
        mavenBom(SpringBootPlugin.BOM_COORDINATES)
    }
}

dependencies {
    api("tools.jackson.core:jackson-databind")
    implementation("tools.jackson.module:jackson-module-kotlin")
    api(platform("software.amazon.awssdk:bom:2.57.1"))
    // 비동기 클라이언트는 쓰지 않으므로 Netty는 뺍니다.
    api("software.amazon.awssdk:s3") {
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    }
    // 배포·운영 모듈이 설정으로 쓰는 RuleStorageProperties(@ConfigurationProperties)에 씁니다.
    implementation("org.springframework.boot:spring-boot")

    // 다른 모듈의 테스트가 S3 대신 메모리 저장소와 Git 규칙 파일로 규칙 묶음을 만들 때 씁니다.
    testFixturesApi("tools.jackson.core:jackson-databind")

    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
