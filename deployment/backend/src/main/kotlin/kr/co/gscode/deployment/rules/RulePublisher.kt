package kr.co.gscode.deployment.rules

import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.model.CreateBucketConfiguration
import software.amazon.awssdk.services.s3.model.CreateBucketRequest
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties

/** 플랫폼 담당자가 검토된 Git 규칙을 올립니다. 불변 묶음을 먼저 검증·업로드한 뒤 current.json만 교체합니다. */
object RulePublisher {
    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size == 2) { "사용법: RulePublisher <규칙 묶음 버전> <policies 경로>" }
        val version = args[0]
        require(RuleService.validVersion(version)) { "규칙 묶음 버전 형식이 올바르지 않습니다." }
        val source = Path.of(args[1]).toAbsolutePath().normalize()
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
        val parser = RuleFileParser()
        val files =
            Files.walk(source).use { paths ->
                paths.filter { Files.isRegularFile(it) && it.fileName.toString().matches(Regex("G-\\d{2}\\.md")) }.sorted().toList()
            }
        require(files.size in 1..100) { "규칙 파일이 없습니다." }
        val objects = linkedMapOf<String, ByteArray>()
        val ids = mutableSetOf<String>()
        files.forEach { path ->
            require(!Files.isSymbolicLink(path) && path.toRealPath().startsWith(source.toRealPath()))
            val relative = source.relativize(path).toString().replace('\\', '/')
            require(relative.matches(Regex("(common|frontend|backend)/G-\\d{2}\\.md")))
            val bytes = Files.readAllBytes(path)
            require(bytes.size <= S3RuleStore.MAX_FILE_BYTES)
            val rule = parser.parse(bytes.toString(Charsets.UTF_8), version)
            require(ids.add(rule.ruleId) && path.fileName.toString() == "${rule.ruleId}.md")
            objects[relative] = bytes
        }
        val manifest = mapper.writeValueAsBytes(PolicyManifest(version, objects.keys.toList()))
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
            // 같은 버전은 덮어쓰지 않습니다. 다시 올릴 때는 새 버전 이름을 씁니다.
            objects["manifest.json"] = manifest
            objects.forEach { (key, bytes) ->
                client.putObject(
                    PutObjectRequest
                        .builder()
                        .bucket(properties.bucket)
                        .key("policies/$version/$key")
                        .ifNoneMatch("*")
                        .build(),
                    RequestBody.fromBytes(bytes),
                )
            }
            client.putObject(
                PutObjectRequest
                    .builder()
                    .bucket(properties.bucket)
                    .key("current.json")
                    .contentType("application/json")
                    .build(),
                RequestBody.fromBytes(mapper.writeValueAsBytes(PolicyPointer(version))),
            )
        }
        println("규칙 묶음 $version 업로드와 현재 버전 적용을 완료했습니다(${files.size}개).")
    }
}
