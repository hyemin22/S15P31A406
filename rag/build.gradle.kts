import org.springframework.boot.gradle.plugin.SpringBootPlugin
import java.net.URI
import java.security.MessageDigest

// 거버넌스 RAG(ADR 0044): 정책 문서 임베딩·검색과 기획서 보안 검토를 배포 백엔드가 라이브러리로 씁니다.
// 실행 앱이 아닌 라이브러리라 Spring Boot 플러그인은 적용하지 않고, 버전만 Spring Boot BOM에 맞춥니다.
plugins {
    kotlin("jvm")
    `java-library`
    `java-test-fixtures`
    id("io.spring.dependency-management")
}

description = "GSCode 거버넌스 RAG 모듈"

dependencyManagement {
    imports {
        mavenBom(SpringBootPlugin.BOM_COORDINATES)
    }
}

dependencies {
    // EmbeddingModel 인터페이스만 씁니다. spring-ai-transformers는 실행 중 PyTorch를 내려받아 쓰지 않습니다(ADR 0044).
    api(platform("org.springframework.ai:spring-ai-bom:2.0.1"))
    api("org.springframework.ai:spring-ai-model")
    // multilingual-e5-small(ONNX)을 직접 실행하고, 토큰화는 HuggingFace 토크나이저(Rust 네이티브 포함)로 합니다.
    implementation("com.microsoft.onnxruntime:onnxruntime:1.21.1")
    implementation("ai.djl.huggingface:tokenizers:0.36.0")
    api("org.springframework:spring-jdbc")
    implementation("org.springframework:spring-tx")
    implementation("tools.jackson.core:jackson-databind")
    implementation("org.slf4j:slf4j-api")

    // 다른 모듈의 테스트가 모델 없이 검색·검토를 돌릴 때 쓰는 결정적 가짜 임베딩입니다.
    testFixturesApi("org.springframework.ai:spring-ai-model")

    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// 실제 e5-small로 임베딩하는 테스트는 모델 파일이 있을 때만 돕니다(./gradlew :rag:downloadE5Model).
tasks.withType<Test>().configureEach {
    systemProperty(
        "gscode.rag.model-dir",
        layout.buildDirectory
            .dir("models/e5-small")
            .get()
            .asFile.absolutePath,
    )
}

/**
 * 로컬 실행·테스트용으로 multilingual-e5-small int8 모델을 내려받습니다. 커밋을 고정하고 SHA-256을 확인합니다.
 * 이미지는 deployment/backend/Dockerfile의 model 단계가 같은 파일을 받습니다. 값을 바꾸면 두 곳을 함께 고칩니다.
 */
tasks.register("downloadE5Model") {
    group = "rag"
    description = "multilingual-e5-small(ONNX int8)과 토크나이저를 build/models/e5-small에 내려받습니다."
    val dir = layout.buildDirectory.dir("models/e5-small")
    outputs.dir(dir)
    doLast {
        val commit = "761b726dd34fb83930e26aab4e9ac3899aa1fa78"
        val files =
            mapOf(
                "onnx/model_quantized.onnx" to
                    ("model_quantized.onnx" to "f80102d3f2a1229f387d3c81909990d8945513e347b0eab049f7de3c6f98c193"),
                "tokenizer.json" to ("tokenizer.json" to "0b44a9d7b51c3c62626640cda0e2c2f70fdacdc25bbbd68038369d14ebdf4c39"),
            )
        val target = dir.get().asFile.apply { mkdirs() }
        files.forEach { (path, nameAndHash) ->
            val (name, sha256) = nameAndHash
            val file = target.resolve(name)

            fun hash() = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
            if (file.exists() && hash() == sha256) return@forEach
            URI("https://huggingface.co/Xenova/multilingual-e5-small/resolve/$commit/$path").toURL().openStream().use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            check(hash() == sha256) { "${name}의 SHA-256이 다릅니다. 파일을 지우고 다시 받으세요." }
        }
    }
}
