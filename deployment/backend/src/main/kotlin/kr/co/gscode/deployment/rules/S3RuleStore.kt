package kr.co.gscode.deployment.rules

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.stereotype.Component
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.NoSuchKeyException
import java.net.URI
import java.time.Duration

@ConfigurationProperties("gscode.rules")
data class RuleStorageProperties(
    val bucket: String = "",
    val endpoint: String = "",
    val region: String = "ap-northeast-2",
    val accessKey: String = "",
    val secretKey: String = "",
    val refreshInterval: Duration = Duration.ofSeconds(5),
)

@Component
class S3RuleStore(
    private val properties: RuleStorageProperties,
) : RuleStore,
    AutoCloseable {
    private val client by lazy { createClient(properties) }

    override fun read(key: String): String? {
        check(properties.bucket.isNotBlank()) { "규칙 저장소가 설정되지 않았습니다." }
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

    override fun close() {
        if (properties.bucket.isNotBlank()) client.close()
    }

    companion object {
        const val MAX_FILE_BYTES = 65_536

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
