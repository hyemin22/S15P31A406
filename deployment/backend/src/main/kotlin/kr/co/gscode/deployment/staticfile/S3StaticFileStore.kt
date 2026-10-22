package kr.co.gscode.deployment.staticfile

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.Delete
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request
import software.amazon.awssdk.services.s3.model.ObjectIdentifier
import java.net.URI

/**
 * AWS SDK로 정적 앱 파일을 지웁니다. 키 목록을 1,000개씩 읽어 한 번에 지웁니다(DeleteObjects 한도).
 * 클라이언트는 버킷 설정이 있을 때 처음 쓸 때 만듭니다.
 */
@Component
class S3StaticFileStore(
    private val properties: StaticFileProperties,
    clientFactory: (StaticFileProperties) -> S3Client = ::createClient,
) : StaticFileStore {
    private val log = LoggerFactory.getLogger(javaClass)
    private val client: S3Client by lazy { clientFactory(properties) }

    override val isEnabled: Boolean
        get() = properties.isEnabled

    override fun deleteDirectory(directory: String): Int {
        require(directory.isNotBlank() && !directory.contains("..")) { "지울 디렉터리가 올바르지 않습니다: $directory" }
        if (!isEnabled) return 0
        val prefix = directory.trimEnd('/') + "/"
        var deleted = 0
        try {
            val pages =
                client.listObjectsV2Paginator(
                    ListObjectsV2Request
                        .builder()
                        .bucket(properties.bucket)
                        .prefix(prefix)
                        .maxKeys(MAX_KEYS_PER_REQUEST)
                        .build(),
                )
            for (page in pages) {
                val keys = page.contents().map { it.key() }
                if (keys.isEmpty()) continue
                deleteKeys(keys)
                deleted += keys.size
            }
        } catch (e: SdkException) {
            log.error("정적 앱 파일을 지우지 못했습니다. bucket={} prefix={}", properties.bucket, prefix, e)
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        }
        log.info("정적 앱 파일을 지웠습니다. bucket={} prefix={} count={}", properties.bucket, prefix, deleted)
        return deleted
    }

    private fun deleteKeys(keys: List<String>) {
        val response =
            client.deleteObjects(
                DeleteObjectsRequest
                    .builder()
                    .bucket(properties.bucket)
                    .delete(
                        Delete
                            .builder()
                            .objects(keys.map { ObjectIdentifier.builder().key(it).build() })
                            .quiet(true)
                            .build(),
                    ).build(),
            )
        val errors = response.errors()
        if (errors.isNotEmpty()) {
            log.error(
                "정적 앱 파일 일부를 지우지 못했습니다. bucket={} count={} first={} {}",
                properties.bucket,
                errors.size,
                errors.first().key(),
                errors.first().code(),
            )
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        }
    }

    companion object {
        /** ListObjectsV2와 DeleteObjects가 한 번에 다루는 최대 키 수입니다. */
        const val MAX_KEYS_PER_REQUEST = 1000

        /**
         * 주소가 있으면 S3 호환 저장소(SeaweedFS)로 보고 경로 방식으로 접근합니다.
         * 호환 저장소가 새 체크섬 헤더를 모를 수 있어, 체크섬은 API가 요구할 때만 붙입니다.
         */
        fun createClient(properties: StaticFileProperties): S3Client =
            S3Client
                .builder()
                .region(Region.of(properties.region))
                .credentialsProvider(
                    if (properties.accessKey.isNotBlank()) {
                        StaticCredentialsProvider.create(AwsBasicCredentials.create(properties.accessKey, properties.secretKey))
                    } else {
                        DefaultCredentialsProvider.builder().build()
                    },
                ).apply {
                    if (properties.endpoint.isNotBlank()) {
                        endpointOverride(URI.create(properties.endpoint))
                        forcePathStyle(true)
                        requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                        responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                    }
                }.build()
    }
}
