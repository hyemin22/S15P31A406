import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension
import org.jlleitschuh.gradle.ktlint.KtlintExtension

// 플러그인 버전은 여기서만 정합니다. 모듈은 버전 없이 `plugins { kotlin("jvm") }`처럼 씁니다.
plugins {
    kotlin("jvm") version "2.3.21" apply false
    kotlin("plugin.spring") version "2.3.21" apply false
    kotlin("plugin.jpa") version "2.3.21" apply false
    id("org.springframework.boot") version "4.1.2" apply false
    id("io.spring.dependency-management") version "1.1.7" apply false
    id("org.jlleitschuh.gradle.ktlint") version "14.2.0" apply false
}

subprojects {
    group = "kr.co.gscode"
    version = "0.0.1-SNAPSHOT"

    repositories {
        mavenCentral()
    }

    // Kotlin 모듈의 공통 설정: JDK 21, 컴파일 옵션, ktlint, JUnit 5
    plugins.withId("org.jetbrains.kotlin.jvm") {
        apply(plugin = "org.jlleitschuh.gradle.ktlint")

        extensions.configure<JavaPluginExtension> {
            toolchain {
                languageVersion = JavaLanguageVersion.of(21)
            }
        }

        extensions.configure<KotlinJvmProjectExtension> {
            compilerOptions {
                freeCompilerArgs.addAll("-Xjsr305=strict", "-Xannotation-default-target=param-property")
            }
        }

        extensions.configure<KtlintExtension> {
            version = "1.5.0"
        }

        tasks.withType<Test>().configureEach {
            useJUnitPlatform()
            // 테스트가 모듈 밖 파일(common/db/schema.sql, development-guardrail/policies 등)을 읽어 입력을 모두 선언하지 못했으므로,
            // 빌드 캐시(CI, S15P31A406-416)에서 결과를 가져오지 않고 늘 실행합니다. 컴파일·ktlint만 캐시합니다.
            outputs.cacheIf { false }
        }
    }
}
