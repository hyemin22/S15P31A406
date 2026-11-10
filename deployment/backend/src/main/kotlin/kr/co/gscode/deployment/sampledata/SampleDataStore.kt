package kr.co.gscode.deployment.sampledata

import kr.co.gscode.deployment.datasource.domain.ObjectStorageLocation
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.S3Configuration
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import java.io.InputStream
import java.net.URI
import java.nio.file.Path
import java.time.Duration

/** 샘플 버킷의 파일 하나입니다. [key]는 버킷 안 전체 경로입니다. */
data class SampleObject(
    val key: String,
    val size: Long,
)

/**
 * 샘플 버킷을 읽고 내보낸 파일을 올려 내려받기 주소를 만듭니다([ADR 0055](docs/wiki/02-architecture/adr/0055-dev-sample-datasets.md) 4절).
 * 배포 플랫폼 역할은 샘플 버킷 읽기와 `exports/` 쓰기만 받습니다.
 */
interface SampleDataStore {
    /** [location] 아래 파일을 키 순서로 최대 [max]개 돌려줍니다. 폴더 표시용 빈 객체(끝이 `/`)는 뺍니다. */
    fun list(
        location: ObjectStorageLocation,
        max: Int,
    ): List<SampleObject>

    fun <T> read(
        bucket: String,
        key: String,
        block: (InputStream) -> T,
    ): T

    fun put(
        bucket: String,
        key: String,
        file: Path,
        contentType: String,
    )

    /** [ttl] 동안 쓰는 내려받기 주소(S3 presigned GET URL)입니다. */
    fun presign(
        bucket: String,
        key: String,
        fileName: String,
        ttl: Duration,
    ): String
}

/** 운영은 Pod Identity, 로컬 E2E는 SeaweedFS 주소·키로 씁니다. */
class S3SampleDataStore(
    properties: SampleDataProperties,
    region: String,
) : SampleDataStore {
    private val credentials: AwsCredentialsProvider =
        if (properties.accessKey.isNotBlank()) {
            StaticCredentialsProvider.create(AwsBasicCredentials.create(properties.accessKey, properties.secretKey))
        } else {
            DefaultCredentialsProvider.builder().build()
        }
    private val endpoint: URI? = properties.endpoint.takeIf { it.isNotBlank() }?.let(URI::create)
    private val pathStyle = S3Configuration.builder().pathStyleAccessEnabled(endpoint != null).build()

    private val s3: S3Client =
        S3Client
            .builder()
            .region(Region.of(region))
            .credentialsProvider(credentials)
            .serviceConfiguration(pathStyle)
            .apply { endpoint?.let(::endpointOverride) }
            .build()

    private val presigner: S3Presigner =
        S3Presigner
            .builder()
            .region(Region.of(region))
            .credentialsProvider(credentials)
            .serviceConfiguration(pathStyle)
            .apply { endpoint?.let(::endpointOverride) }
            .build()

    override fun list(
        location: ObjectStorageLocation,
        max: Int,
    ): List<SampleObject> {
        val result = mutableListOf<SampleObject>()
        var token: String? = null
        do {
            val page =
                s3.listObjectsV2 {
                    it
                        .bucket(location.bucket)
                        .prefix(location.path ?: "")
                        .maxKeys(minOf(1000, max + 1))
                        .continuationToken(token)
                }
            page.contents().filterNot { it.key().endsWith("/") }.forEach { result += SampleObject(it.key(), it.size()) }
            token = page.nextContinuationToken()
        } while (token != null && result.size <= max)
        return result.take(max + 1)
    }

    override fun <T> read(
        bucket: String,
        key: String,
        block: (InputStream) -> T,
    ): T = s3.getObject { it.bucket(bucket).key(key) }.use(block)

    override fun put(
        bucket: String,
        key: String,
        file: Path,
        contentType: String,
    ) {
        s3.putObject({ it.bucket(bucket).key(key).contentType(contentType) }, RequestBody.fromFile(file))
    }

    override fun presign(
        bucket: String,
        key: String,
        fileName: String,
        ttl: Duration,
    ): String =
        presigner
            .presignGetObject {
                it.signatureDuration(ttl).getObjectRequest { request ->
                    request.bucket(bucket).key(key).responseContentDisposition("attachment; filename=\"$fileName\"")
                }
            }.url()
            .toString()
}
