package kr.co.gscode.common.rules

import org.springframework.boot.context.properties.ConfigurationProperties
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.NoSuchKeyException
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import java.net.URI
import java.time.Duration

/** S3/SeaweedFS 모두 같은 키 형식으로 읽습니다. null은 객체가 없을 때만 반환합니다. */
interface RuleStore {
    fun read(key: String): String?
}

/** 새 규칙 묶음을 올리고 현재 버전을 바꾸고 지난 묶음을 지우는 쪽(운영 관리, 첫 묶음 업로드 도구)이 씁니다. */
interface WritableRuleStore : RuleStore {
    /** `policies/` 아래 버전 폴더 이름입니다. 묶음 목록이 없는(올리다 멈춘) 폴더도 들어 있습니다. */
    fun versionNames(): List<String>

    /** 객체가 없을 때만 만듭니다. 이미 있으면 [RuleObjectExistsException]을 던집니다. 묶음은 이렇게 올려 덮어쓰지 않습니다. */
    fun create(
        key: String,
        bytes: ByteArray,
    )

    /** 객체를 만들거나 덮어씁니다. 현재 버전 포인터(current.json)와 묶음 삭제 표시에만 씁니다. */
    fun put(
        key: String,
        bytes: ByteArray,
    )

    /** [prefix]로 시작하는 객체 키입니다. 지울 묶음의 파일을 찾을 때 씁니다. */
    fun keys(prefix: String): List<String>

    /** 객체를 지웁니다. 없으면 아무 일도 하지 않습니다. */
    fun delete(key: String)
}

class RuleObjectExistsException(
    key: String,
) : IllegalStateException("이미 있는 객체입니다: $key")

@ConfigurationProperties("gscode.rules")
data class RuleStorageProperties(
    val bucket: String = "",
    val endpoint: String = "",
    val region: String = "ap-northeast-2",
    val accessKey: String = "",
    val secretKey: String = "",
    val refreshInterval: Duration = Duration.ofSeconds(5),
)

class S3RuleStore(
    private val properties: RuleStorageProperties,
) : WritableRuleStore,
    AutoCloseable {
    private val client by lazy { createClient(properties) }

    override fun read(key: String): String? {
        requireBucket()
        return try {
            client
                .getObject(
                    GetObjectRequest
                        .builder()
                        .bucket(properties.bucket)
                        .key(key)
                        .build(),
                ).use { response ->
                    val bytes = response.readNBytes(MAX_FILE_BYTES + 1)
                    check(bytes.size <= MAX_FILE_BYTES) { "규칙 파일 크기 제한을 넘었습니다." }
                    bytes.toString(Charsets.UTF_8)
                }
        } catch (_: NoSuchKeyException) {
            null
        }
    }

    override fun versionNames(): List<String> {
        requireBucket()
        return client
            .listObjectsV2Paginator { it.bucket(properties.bucket).prefix(RuleBundles.POLICIES_PREFIX).delimiter("/") }
            .commonPrefixes()
            .map { it.prefix().removePrefix(RuleBundles.POLICIES_PREFIX).removeSuffix("/") }
            .filter { RuleBundles.validVersion(it) }
    }

    override fun create(
        key: String,
        bytes: ByteArray,
    ) {
        try {
            putObject(key, bytes) { it.ifNoneMatch("*") }
        } catch (e: S3Exception) {
            // 412: 이미 있는 객체, 409: 같은 키를 동시에 올리는 중
            if (e.statusCode() == 412 || e.statusCode() == 409) throw RuleObjectExistsException(key)
            throw e
        }
    }

    override fun put(
        key: String,
        bytes: ByteArray,
    ) = putObject(key, bytes) { it }

    override fun keys(prefix: String): List<String> {
        requireBucket()
        return client
            .listObjectsV2Paginator { it.bucket(properties.bucket).prefix(prefix) }
            .contents()
            .map { it.key() }
    }

    override fun delete(key: String) {
        requireBucket()
        client.deleteObject(
            DeleteObjectRequest
                .builder()
                .bucket(properties.bucket)
                .key(key)
                .build(),
        )
    }

    private fun putObject(
        key: String,
        bytes: ByteArray,
        condition: (PutObjectRequest.Builder) -> PutObjectRequest.Builder,
    ) {
        requireBucket()
        client.putObject(
            condition(
                PutObjectRequest
                    .builder()
                    .bucket(properties.bucket)
                    .key(key)
                    .contentType(if (key.endsWith(".json")) "application/json" else "text/markdown; charset=utf-8"),
            ).build(),
            RequestBody.fromBytes(bytes),
        )
    }

    private fun requireBucket() = check(properties.bucket.isNotBlank()) { "규칙 저장소가 설정되지 않았습니다." }

    override fun close() {
        if (properties.bucket.isNotBlank()) client.close()
    }

    companion object {
        const val MAX_FILE_BYTES = RuleBundles.MAX_FILE_BYTES

        fun createClient(properties: RuleStorageProperties): S3Client =
            S3Client
                .builder()
                .region(Region.of(properties.region))
                .credentialsProvider(
                    if (properties.accessKey.isNotBlank()) {
                        StaticCredentialsProvider.create(AwsBasicCredentials.create(properties.accessKey, properties.secretKey))
                    } else {
                        DefaultCredentialsProvider.builder().build()
                    },
                ).overrideConfiguration { it.apiCallTimeout(Duration.ofSeconds(15)).apiCallAttemptTimeout(Duration.ofSeconds(10)) }
                .apply {
                    if (properties.endpoint.isNotBlank()) {
                        endpointOverride(URI.create(properties.endpoint))
                        forcePathStyle(true)
                        requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                        responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                    }
                }.build()
    }
}
