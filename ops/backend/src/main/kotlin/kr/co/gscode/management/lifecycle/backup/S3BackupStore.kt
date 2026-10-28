package kr.co.gscode.management.lifecycle.backup

import kr.co.gscode.management.lifecycle.domain.RunningOperation
import org.springframework.stereotype.Component
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.S3Configuration
import software.amazon.awssdk.services.s3.model.GetObjectTaggingRequest
import software.amazon.awssdk.services.s3.model.HeadObjectRequest
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.PutObjectTaggingRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import software.amazon.awssdk.services.s3.model.ServerSideEncryption
import software.amazon.awssdk.services.s3.model.Tag
import software.amazon.awssdk.services.s3.model.Tagging
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

/** 검증한 덤프만 저장한다. 시작 기록으로 키를 결정하고 객체 메타데이터로 재시작 후에도 같은 작업의 백업을 찾는다. */
@Component
class S3BackupStore(
    private val properties: BackupProperties,
) : AutoCloseable {
    private val clientDelegate =
        lazy {
            require(properties.bucket.isNotBlank()) { "백업 버킷 설정이 필요합니다" }
            S3Client
                .builder()
                .region(Region.of(properties.region))
                .overrideConfiguration(
                    ClientOverrideConfiguration
                        .builder()
                        .apiCallTimeout(properties.timeout)
                        .apiCallAttemptTimeout(Duration.ofSeconds(30))
                        .build(),
                ).apply {
                    if (properties.endpoint.isNotBlank()) {
                        endpointOverride(URI.create(properties.endpoint))
                        forcePathStyle(true)
                        serviceConfiguration(S3Configuration.builder().chunkedEncodingEnabled(false).build())
                        requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                        responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                    }
                }.build()
        }

    private val client by clientDelegate

    /**
     * 작은 객체를 올려 쓰기 권한을 확인한다. 지우지 않는다. 운영 관리 역할에는 삭제 권한이 없고,
     * 버킷 수명 주기가 `backup/.checks/`를 하루 뒤 지운다(infra/terraform/platform/s3.tf).
     */
    fun precheck() {
        client.putObject(request("$CHECK_PREFIX${UUID.randomUUID()}").build(), RequestBody.fromBytes(byteArrayOf(1)))
    }

    fun find(operation: RunningOperation): String? {
        val key = key(operation)
        val head =
            try {
                client.headObject(
                    HeadObjectRequest
                        .builder()
                        .bucket(properties.bucket)
                        .key(key)
                        .build(),
                )
            } catch (e: S3Exception) {
                if (e.statusCode() == 404) return null
                throw e
            }
        check(head.metadata()[EVENT_ID] == operation.startedEventId.toString()) { "다른 작업의 백업과 키가 충돌합니다" }
        check(head.contentLength() > 0) { "저장된 백업이 비어 있습니다" }
        return key
    }

    fun put(
        operation: RunningOperation,
        file: Path,
    ): String {
        val size = Files.size(file)
        require(size > 0) { "빈 백업은 업로드할 수 없습니다" }
        val key = key(operation)
        try {
            client.putObject(
                request(key).ifNoneMatch("*").metadata(mapOf(EVENT_ID to operation.startedEventId.toString())).build(),
                RequestBody.fromFile(file),
            )
        } catch (e: S3Exception) {
            // 다른 리더가 먼저 같은 작업을 끝냈으면 그 객체를 쓴다. 다른 작업의 백업은 덮어쓰지 않는다.
            if (e.statusCode() != 412) throw e
            return checkNotNull(find(operation)) { "먼저 저장된 백업을 찾지 못했습니다" }
        }
        checkNotNull(find(operation)) { "업로드한 백업을 찾지 못했습니다" }
        val head = client.headObject { it.bucket(properties.bucket).key(key) }
        check(head.contentLength() == size) { "업로드한 백업 크기가 다릅니다" }
        return key
    }

    fun tagDisposed(appId: Long) {
        val pages =
            client.listObjectsV2Paginator(
                ListObjectsV2Request
                    .builder()
                    .bucket(properties.bucket)
                    .prefix("backup/$appId/")
                    .build(),
            )
        for (page in pages) {
            for (item in page.contents()) {
                val old =
                    client.getObjectTagging(
                        GetObjectTaggingRequest
                            .builder()
                            .bucket(properties.bucket)
                            .key(item.key())
                            .build(),
                    )
                val tags =
                    old.tagSet().filter { it.key() != "disposed" } +
                        Tag
                            .builder()
                            .key("disposed")
                            .value("true")
                            .build()
                client.putObjectTagging(
                    PutObjectTaggingRequest
                        .builder()
                        .bucket(properties.bucket)
                        .key(item.key())
                        .tagging(Tagging.builder().tagSet(tags).build())
                        .build(),
                )
            }
        }
    }

    /**
     * KMS 키를 설정하면 SSE-KMS, 없으면 AWS에서는 SSE-S3로 암호화를 요청한다(운영 버킷 기본 암호화와 같음).
     * 로컬 S3 호환 저장소(`endpoint` 설정)는 암호화 헤더 없이 시험한다.
     */
    private fun request(key: String): PutObjectRequest.Builder =
        PutObjectRequest.builder().bucket(properties.bucket).key(key).apply {
            if (properties.kmsKeyId.isNotBlank()) {
                serverSideEncryption(ServerSideEncryption.AWS_KMS)
                ssekmsKeyId(properties.kmsKeyId)
            } else if (properties.endpoint.isBlank()) {
                serverSideEncryption(ServerSideEncryption.AES256)
            }
        }

    private fun key(operation: RunningOperation): String = "backup/${operation.appId}/${KEY_TIME.format(operation.startedAt)}.dump"

    override fun close() {
        if (clientDelegate.isInitialized()) client.close()
    }

    companion object {
        private const val EVENT_ID = "started-event-id"

        /** 쓰기 사전 점검 객체의 접두사. 버킷 수명 주기가 하루 뒤 지운다. */
        const val CHECK_PREFIX = "backup/.checks/"
        private val KEY_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneId.of("Asia/Seoul"))
    }
}
