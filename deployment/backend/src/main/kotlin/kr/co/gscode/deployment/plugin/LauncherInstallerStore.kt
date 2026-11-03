package kr.co.gscode.deployment.plugin

import kr.co.gscode.common.rules.RuleStorageProperties
import kr.co.gscode.common.rules.S3RuleStore
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import tools.jackson.databind.json.JsonMapper

data class LauncherArtifact(
    val metadata: ByteArray,
    val executable: ByteArray,
)

fun interface LauncherInstallerStore {
    fun get(
        version: String,
        sourceSha256: String,
    ): LauncherArtifact
}

/** 전용 설치기 버킷과 기존 AWS 인증을 사용한다. 요청에서 S3 키를 받지 않는다. */
@Component
class S3LauncherInstallerStore(
    private val properties: RuleStorageProperties,
    private val mapper: JsonMapper,
    @Value("\${gscode.launcher.s3-prefix:launchers/production}") private val prefix: String = "launchers/production",
    @Value("\${gscode.launcher.s3-bucket:}") private val bucket: String = "",
    clientFactory: (RuleStorageProperties) -> S3Client = S3RuleStore::createClient,
) : LauncherInstallerStore {
    private val client: S3Client by lazy { clientFactory(properties) }

    override fun get(
        version: String,
        sourceSha256: String,
    ): LauncherArtifact {
        check(storageBucket.isNotBlank())
        check(Regex("launchers/[a-z0-9][a-z0-9/_-]*").matches(prefix) && !prefix.contains("//") && !prefix.endsWith('/'))
        check(Regex("\\d+\\.\\d+\\.\\d+").matches(version))
        check(Regex("[a-f0-9]{64}").matches(sourceSha256))
        val base = "$prefix/$version/$sourceSha256"
        val stem = "$base/GSCode-Setup-$version"
        val release = mapper.readTree(read("$base/release.json", 16384))
        check(release.path("launcherVersion").asString() == version)
        check(release.path("sourceSha256").asString() == sourceSha256)
        check(release.path("exeKey").asString() == "$stem.exe")
        check(release.path("metadataKey").asString() == "$stem.json")
        val metadata = read("$stem.json", 16384)
        val executable = read("$stem.exe", 64 * 1024 * 1024)
        check(release.path("sha256").asString() == PluginBundleService.sha256(executable))
        return LauncherArtifact(metadata, executable)
    }

    private fun read(
        key: String,
        maxBytes: Int,
    ): ByteArray =
        client
            .getObject(
                GetObjectRequest
                    .builder()
                    .bucket(storageBucket)
                    .key(key)
                    .build(),
            ).use { stream ->
                check(stream.response().contentLength() in 1..maxBytes.toLong())
                stream.readNBytes(maxBytes + 1).also { check(it.size in 1..maxBytes) }
            }

    private val storageBucket: String get() = bucket.ifBlank { properties.bucket }
}
