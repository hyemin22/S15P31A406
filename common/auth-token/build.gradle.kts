import org.springframework.boot.gradle.plugin.SpringBootPlugin

// 인증 서버가 발급하는 플랫폼 JWT의 규칙(클레임, 역할, 검증)을 인증·배포·운영 모듈이 함께 씁니다.
// 실행 앱이 아닌 라이브러리라 Spring Boot 플러그인은 적용하지 않고, 버전만 Spring Boot BOM에 맞춥니다.
plugins {
    kotlin("jvm")
    `java-library`
    `java-test-fixtures`
    id("io.spring.dependency-management")
}

description = "GSCode 플랫폼 JWT 공통 모듈"

dependencyManagement {
    imports {
        mavenBom(SpringBootPlugin.BOM_COORDINATES)
    }
}

dependencies {
    api("org.springframework.security:spring-security-oauth2-resource-server")
    api("org.springframework.security:spring-security-oauth2-jose")
    // 배포·운영 모듈이 @Import하는 검증 설정(@ConfigurationProperties)에 씁니다.
    implementation("org.springframework.boot:spring-boot")

    // 다른 모듈의 테스트가 테스트용 RSA 키로 토큰을 만들 때 씁니다.
    testFixturesApi("org.springframework.security:spring-security-oauth2-jose")

    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
