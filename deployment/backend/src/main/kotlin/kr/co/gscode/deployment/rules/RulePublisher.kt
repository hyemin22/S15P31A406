package kr.co.gscode.deployment.rules

import kr.co.gscode.common.rules.DeployedRules
import kr.co.gscode.common.rules.RuleFile
import kr.co.gscode.common.rules.RuleStorageProperties
import kr.co.gscode.common.rules.S3RuleStore
import software.amazon.awssdk.services.s3.model.S3Exception
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.Properties

/**
 * Git의 `development-guardrail/policies/`를 지금 규칙으로 S3(로컬은 SeaweedFS) `rules/`에 올리는 도구입니다(ADR 0040).
 * 운영은 master에 병합될 때 GitLab CI(`rules-upload`)가 실행하고, 로컬 E2E는 사람이 실행합니다. 버전 없이 같은 위치에 덮어씁니다.
 * 올린 커밋은 두 번째 인자로 받고, 없으면 환경 변수 `CI_COMMIT_SHA`를 씁니다.
 */
object RulePublisher {
    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size in 1..2) { "사용법: RulePublisher <policies 경로> [커밋]" }
        val source = Path.of(args[0]).toAbsolutePath().normalize()
        val commitSha = args.getOrNull(1)?.takeIf { it.isNotBlank() } ?: System.getenv("CI_COMMIT_SHA")
        val local = Properties()
        Path.of(".env").takeIf(Files::isRegularFile)?.let { Files.newBufferedReader(it).use(local::load) }

        fun setting(
            key: String,
            default: String = "",
        ): String {
            val raw = System.getenv(key) ?: local.getProperty(key) ?: default
            return Regex("\\$\\{([A-Z0-9_]+)}").replace(raw) {
                System.getenv(it.groupValues[1])
                    ?: local.getProperty(it.groupValues[1]).orEmpty()
            }
        }
        val properties =
            RuleStorageProperties(
                bucket = setting("RULES_BUCKET"),
                endpoint = setting("RULES_ENDPOINT"),
                region = setting("AWS_REGION", "ap-northeast-2"),
                accessKey = setting("RULES_ACCESS_KEY"),
                secretKey = setting("RULES_SECRET_KEY"),
            )
        require(properties.bucket.isNotBlank()) { "RULES_BUCKET 설정이 필요합니다." }
        val mapper = JsonMapper.builder().findAndAddModules().build()
        val files =
            Files.walk(source).use { paths ->
                paths.filter { Files.isRegularFile(it) && it.fileName.toString().matches(Regex("G-\\d{2}\\.md")) }.sorted().toList()
            }
        val ruleFiles =
            files.map { path ->
                require(!Files.isSymbolicLink(path) && path.toRealPath().startsWith(source.toRealPath()))
                RuleFile(source.relativize(path).toString().replace('\\', '/'), Files.readString(path))
            }
        // 올리기 전에 모든 파일을 검증합니다. 하나라도 틀리면 아무것도 올리지 않습니다.
        DeployedRules(S3RuleStore(properties), mapper).validate(ruleFiles)
        // 로컬 SeaweedFS만 버킷을 만듭니다. 운영 버킷은 Terraform이 만들고, CI 계정에는 버킷을 확인하거나 만드는 권한이 없습니다.
        if (properties.endpoint.isNotBlank()) {
            S3RuleStore.createClient(properties).use { client ->
                try {
                    client.headBucket { it.bucket(properties.bucket) }
                } catch (e: S3Exception) {
                    if (e.statusCode() != 404) throw e
                    client.createBucket { it.bucket(properties.bucket) }
                }
            }
        }
        val manifest = S3RuleStore(properties).use { store -> DeployedRules(store, mapper).upload(ruleFiles, commitSha, Instant.now()) }
        println("개발 규칙 ${manifest.files.size}개를 rules/에 올렸습니다(커밋 ${manifest.commitSha ?: "없음"}).")
    }
}
