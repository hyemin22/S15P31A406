import org.springframework.boot.gradle.plugin.SpringBootPlugin

// Teams·Outlook 워크플로 webhook 발송(채널, 메시지, HTTP 발송·재시도, 설정)을 운영 관리와 배포 플랫폼이 함께 씁니다(S15P31A406-275).
// 받는 사람과 알림 문구는 쓰는 앱이 정하고, 이 모듈은 커밋 뒤 켜져 있는 채널로 보내기만 합니다.
// 실행 앱이 아닌 라이브러리라 Spring Boot 플러그인은 적용하지 않고, 버전만 Spring Boot BOM에 맞춥니다.
plugins {
    kotlin("jvm")
    `java-library`
    id("io.spring.dependency-management")
}

description = "GSCode 외부 알림(Teams·Outlook 웹훅) 공통 모듈"

dependencyManagement {
    imports {
        mavenBom(SpringBootPlugin.BOM_COORDINATES)
    }
}

dependencies {
    api("org.springframework:spring-context")
    implementation("org.springframework:spring-tx")
    implementation("org.springframework:spring-web")
    // NotificationWebhookProperties(@ConfigurationProperties)와 applicationTaskExecutor 빈 이름에 씁니다.
    implementation("org.springframework.boot:spring-boot")
    implementation("org.springframework.boot:spring-boot-autoconfigure")
    // RestClient가 메시지를 JSON으로 보낼 때 씁니다.
    implementation("tools.jackson.core:jackson-databind")
    implementation("org.slf4j:slf4j-api")

    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
