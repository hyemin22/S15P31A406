import java.util.zip.ZipFile

plugins {
    kotlin("jvm")
    kotlin("plugin.spring")
    kotlin("plugin.jpa")
    id("org.springframework.boot")
    id("io.spring.dependency-management")
}

springBoot {
    mainClass.set("kr.co.gscode.deployment.DeploymentApplicationKt")
}

tasks.register<JavaExec>("publishRules") {
    group = "application"
    description = "Git의 규칙을 지금 규칙으로 S3 또는 로컬 SeaweedFS의 rules/에 올립니다(ADR 0040). -PcommitSha 선택(없으면 CI_COMMIT_SHA)"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("kr.co.gscode.deployment.rules.RulePublisher")
    workingDir = rootProject.projectDir
    doFirst {
        args(
            rootProject.file("development-guardrail/policies").absolutePath,
            providers.gradleProperty("commitSha").getOrElse(""),
        )
    }
}

// 실행 파일·플러그인 원본만 묶습니다. 설정·테스트·생성 파일은 배포 묶음에 들어가지 않습니다.
val launcherBundle =
    tasks.register<Zip>("launcherBundle") {
        archiveFileName.set("gscode-start.zip")
        destinationDirectory.set(layout.buildDirectory.dir("launcher-bundle"))
        from(rootProject.file("tools/start-launcher")) {
            include("windows/*.ps1", "windows/*.psm1", "Install-GSCode*.cmd", "launcher.json")
        }
        from(rootProject.file("development-guardrail/plugins")) {
            into("plugins")
            include("**/*.json", "**/*.md", "**/*.ps1", "**/*.html", "**/*.yaml", "**/*.css")
            include("gscode/skills/gscode-plan/assets/selection-ui/**")
            exclude("**/__pycache__/**", "**/node_modules/**")
        }
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
    }

// Docker 빌드에서 원본을 복사하지 않으면 Zip 태스크가 NO-SOURCE로 끝날 수 있습니다.
// 빈 설치 파일을 운영에서 제공하지 않도록 실제 생성된 ZIP을 빌드 중 검사합니다.
val verifyLauncherBundle =
    tasks.register("verifyLauncherBundle") {
        dependsOn(launcherBundle)
        val archive = launcherBundle.flatMap { it.archiveFile }
        inputs.file(archive)
        doLast {
            ZipFile(archive.get().asFile).use { zip ->
                val required =
                    listOf(
                        "Install-GSCode-Codex.cmd",
                        "Install-GSCode-Claude.cmd",
                        "windows/Install-GSCode.ps1",
                        "windows/Run-Codex.ps1",
                        "windows/Run-Claude.ps1",
                        "windows/GSCode.Launcher.psm1",
                        "windows/GSCode.Apps.psm1",
                        "windows/GSCode.AppSettings.psm1",
                        "windows/GSCode.SetupState.psm1",
                        "windows/GSCode.SetupConnection.psm1",
                        "windows/Setup-Support.ps1",
                        "windows/GSCode.Setup.psm1",
                        "windows/GSCode.SetupResume.psm1",
                        "windows/Prepare-Wsl.ps1",
                        "windows/GSCode.Wsl.psm1",
                        "windows/GSCode.ContainerRuntime.psm1",
                        "launcher.json",
                        "plugins/.agents/plugins/marketplace.json",
                        "plugins/.claude-plugin/marketplace.json",
                        "plugins/gscode/plugin.json",
                        "plugins/gscode/.claude-plugin/plugin.json",
                        "plugins/gscode/mcp.json",
                        "plugins/gscode/mcp/choice-server.ps1",
                        "plugins/gscode/.mcp.json",
                        "plugins/gscode/skills/gscode-plan/SKILL.md",
                        "plugins/gscode/skills/gscode-plan/scripts/dynamic-preview.ps1",
                        "plugins/gscode/skills/gscode-plan/assets/preview-theme.css",
                        "plugins/gscode/skills/gscode-deploy/SKILL.md",
                        "plugins/gscode/skills/gscode-plan/assets/selection-ui/index.html",
                    )
                val missing = required.filter { zip.getEntry(it) == null }
                check(missing.isEmpty()) { "시작 도우미 ZIP에 필수 파일이 없습니다: ${missing.joinToString()}" }
                val assets =
                    zip
                        .entries()
                        .asSequence()
                        .map { it.name }
                        .filter {
                            it.startsWith("plugins/gscode/skills/gscode-plan/assets/selection-ui/assets/")
                        }.toList()
                check(assets.any { it.endsWith(".js") } && assets.any { it.endsWith(".woff2") }) {
                    "시작 도우미 ZIP에 선택 화면의 스크립트·폰트가 없습니다."
                }
            }
        }
    }

tasks.processResources {
    dependsOn(verifyLauncherBundle)
    from(launcherBundle) { into("launcher") }
}

dependencies {
    implementation(project(":auth-token"))
    implementation(project(":rules"))
    // 거버넌스 RAG: 정책 문서 임베딩·검색과 기획서 보안 검토(ADR 0044)
    implementation(project(":rag"))
    // 공개 심사 결과를 Teams·Outlook으로 보냅니다(운영 관리와 함께 쓰는 발송 모듈).
    implementation(project(":notification-webhook"))
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("tools.jackson.module:jackson-module-kotlin")
    implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:3.1.1")
    // 프로젝트를 삭제할 때 정적 앱 파일(S3)을 지웁니다(ADR 0017). 비동기 클라이언트는 쓰지 않으므로 Netty는 뺍니다.
    // AI 코딩 도구가 부르는 MCP 서버(/mcp, ADR 0019). 도구는 REST API에서 만들어 코드로 등록합니다.
    implementation(platform("org.springframework.ai:spring-ai-bom:2.0.1"))
    implementation("org.springframework.ai:spring-ai-starter-mcp-server-webmvc")
    implementation(platform("software.amazon.awssdk:bom:2.57.1"))
    implementation("software.amazon.awssdk:s3") {
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    }
    // 앱 환경 변수를 Parameter Store에 씁니다(ADR 0034).
    implementation("software.amazon.awssdk:ssm") {
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    }
    // 앱 전용 DB(ADR 0035): RDS IAM 토큰, 남은 저장공간(CloudWatch FreeStorageSpace), 앱 pod의 Pod Identity 연결(EKS)
    implementation("software.amazon.awssdk:rds") {
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    }
    implementation("software.amazon.awssdk:ecr") {
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    }
    implementation("software.amazon.awssdk:cloudwatch") {
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    }
    implementation("software.amazon.awssdk:eks") {
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    }
    // Athena 테이블 데이터 소스의 Glue 위치 확인, 앱별 Athena 작업 그룹과 하루 사용량(ADR 0043)
    implementation("software.amazon.awssdk:glue") {
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    }
    implementation("software.amazon.awssdk:athena") {
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    }
    // 오브젝트 스토리지 업로드 차단 정책(고객 관리 IAM 정책 하나의 버전만 바꿈, ADR 0043)
    implementation("software.amazon.awssdk:iam") {
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    }
    developmentOnly("org.springframework.boot:spring-boot-docker-compose")
    runtimeOnly("io.micrometer:micrometer-registry-prometheus")
    runtimeOnly("org.postgresql:postgresql")
    testImplementation(testFixtures(project(":auth-token")))
    testImplementation(testFixtures(project(":rag")))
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

allOpen {
    annotation("jakarta.persistence.Entity")
    annotation("jakarta.persistence.MappedSuperclass")
    annotation("jakarta.persistence.Embeddable")
}

tasks.withType<Test> {
    systemProperty("spring.profiles.active", "test")
}

// 로컬 실행은 local 프로필로 띄웁니다. SPRING_PROFILES_ACTIVE를 지정하면 그 값을 씁니다.
// 로컬 개발(bootRun)에서만 API 문서(OpenAPI·Swagger UI)를 켭니다. 기본값은 꺼짐이고, 배포 이미지(java -jar)에는 적용되지 않습니다(S15P31A406-573).
tasks.withType<org.springframework.boot.gradle.tasks.run.BootRun> {
    systemProperty("spring.profiles.active", System.getenv("SPRING_PROFILES_ACTIVE") ?: "local")
    environment("SPRINGDOC_APIDOCS_ENABLED", System.getenv("SPRINGDOC_APIDOCS_ENABLED") ?: "true")
    environment("SPRINGDOC_SWAGGERUI_ENABLED", System.getenv("SPRINGDOC_SWAGGERUI_ENABLED") ?: "true")
}

// 통합 테스트 DB는 공통 스키마 원본으로 만듭니다(ADR 0026). 테스트 리소스 db/schema.sql로 복사합니다.
tasks.named<ProcessResources>("processTestResources") {
    from(rootProject.file("common/db/schema.sql")) { into("db") }
}
