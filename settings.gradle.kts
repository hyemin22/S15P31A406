plugins {
    // 로컬에 JDK 21이 없으면 toolchain을 자동으로 내려받습니다.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "gscode"

// 백엔드 모듈을 한 빌드로 묶습니다. 저장소 루트에서 `./gradlew :<모듈>:<태스크>`로 실행합니다.
include("auth-token", "rules", "notification-webhook", "rag", "auth", "deployment", "ops")
include("oidc-probe")
project(":oidc-probe").projectDir = file("tools/oidc-probe")

// Node/PGlite 검증은 명시적으로 선택한 경우에만 일반 빌드에 포함합니다.
if (providers.gradleProperty("pgliteProbe").isPresent) {
    include("pglite-probe")
    project(":pglite-probe").projectDir = file("tools/pglite-probe")
}

project(":auth-token").projectDir = file("common/auth-token")
project(":rules").projectDir = file("common/rules")
project(":notification-webhook").projectDir = file("common/notification-webhook")
// 거버넌스 RAG(기획서 보안 검토, ADR 0044). 배포 백엔드가 라이브러리로 포함합니다.
project(":rag").projectDir = file("rag")
project(":deployment").projectDir = file("deployment/backend")
project(":ops").projectDir = file("ops/backend")
