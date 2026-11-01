package kr.co.gscode.deployment.rules

import kr.co.gscode.common.rules.PolicyManifest
import kr.co.gscode.common.rules.RuleBundleWriter
import kr.co.gscode.common.rules.RuleBundles
import kr.co.gscode.common.rules.RuleChecks
import kr.co.gscode.common.rules.RuleFile
import kr.co.gscode.common.rules.RuleFileParser
import kr.co.gscode.common.rules.RuleStorageProperties
import kr.co.gscode.common.rules.S3RuleStore
import software.amazon.awssdk.services.s3.model.CreateBucketConfiguration
import software.amazon.awssdk.services.s3.model.CreateBucketRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.Properties

/**
 * Git의 `development-guardrail/policies/`를 첫 규칙 묶음으로 올리는 도구입니다. 빈 저장소(새 환경)를 준비할 때만 씁니다.
 * 그 뒤의 규칙 변경은 운영 관리 화면에서 발행합니다(ADR 0025). 검사 버전은 `-PcheckRef`가 없으면 묶음 버전과 같습니다.
 */
object RulePublisher {
    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size in 2..3) { "사용법: RulePublisher <규칙 묶음 버전> <policies 경로> [검사 버전]" }
        val version = args[0]
        require(RuleBundles.validVersion(version)) { "규칙 묶음 버전 형식이 올바르지 않습니다." }
        val source = Path.of(args[1]).toAbsolutePath().normalize()
        val checkRef = args.getOrNull(2)?.takeIf { it.isNotBlank() } ?: version
        require(RuleChecks.supports(checkRef)) { "Jenkins가 지원하지 않는 검사 버전입니다: $checkRef (지원: ${RuleChecks.checkRefs})" }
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
        RuleBundles(S3RuleStore(properties), mapper).validate(ruleFiles, version)
        // 머리말 auto_check: true 중 검사 버전에 구현이 있는 규칙만 자동 검사합니다(ADR 0025).
        val autoCheckIds =
            ruleFiles.filter { RuleFileParser.autoCheck(it.source) }.map { it.path.substringAfterLast('/').removeSuffix(".md") }
        S3RuleStore.createClient(properties).use { client ->
            try {
                client.headBucket { it.bucket(properties.bucket) }
            } catch (e: S3Exception) {
                if (e.statusCode() != 404) throw e
                client.createBucket(
                    CreateBucketRequest
                        .builder()
                        .bucket(properties.bucket)
                        .apply {
                            if (properties.endpoint.isBlank() && properties.region != "us-east-1") {
                                createBucketConfiguration(CreateBucketConfiguration.builder().locationConstraint(properties.region).build())
                            }
                        }.build(),
                )
            }
        }
        // 같은 버전은 덮어쓰지 않습니다. 다시 올릴 때는 새 버전 이름을 씁니다.
        S3RuleStore(properties).use { store ->
            RuleBundleWriter(store, mapper).publish(
                ruleFiles,
                PolicyManifest(
                    policySetVersion = version,
                    files = ruleFiles.map { it.path },
                    checkRef = checkRef,
                    checkedRuleIds = RuleChecks.checkedRuleIds(checkRef, autoCheckIds),
                    publishedAt = Instant.now(),
                ),
            )
        }
        println("규칙 묶음 $version(검사 버전 $checkRef) 업로드와 현재 버전 적용을 완료했습니다(${files.size}개).")
    }
}
