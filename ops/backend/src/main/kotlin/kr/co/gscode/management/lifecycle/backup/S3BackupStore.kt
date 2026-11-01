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
import software.amazon.awssdk.services.s3.model.Delete
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.HeadObjectRequest
import software.amazon.awssdk.services.s3.model.ObjectIdentifier
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import software.amazon.awssdk.services.s3.model.ServerSideEncryption
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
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
     * 작은 객체를 올려 쓰기 권한을 확인한다. 검사 객체는 즉시 지우지 않고,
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
        metadata: Map<String, String> = emptyMap(),
    ): String {
        val size = Files.size(file)
        require(size > 0) { "빈 백업은 업로드할 수 없습니다" }
        val key = key(operation)
        try {
            client.putObject(
                request(key).ifNoneMatch("*").metadata(metadata + (EVENT_ID to operation.startedEventId.toString())).build(),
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

    /** 백업 객체가 있고 비어 있지 않은지 확인한다(복구 사전 점검). */
    fun exists(key: String): Boolean {
        val head =
            try {
                client.headObject { it.bucket(properties.bucket).key(key) }
            } catch (e: S3Exception) {
                if (e.statusCode() == 404) return false
                throw e
            }
        return head.contentLength() > 0
    }

    /** 복구 성공 뒤 해당 앱의 백업만 지운다. 재시도 중 이미 없으면 그대로 성공한다. */
    fun delete(
        appId: Long,
        key: String,
    ) {
        require((key.startsWith("backup/$appId/") || key.startsWith("stopped/$appId/")) && !key.contains("..")) { "다른 앱의 백업은 지울 수 없습니다" }
        if (key.startsWith("stopped/")) {
            client.listObjectVersionsPaginator { it.bucket(properties.bucket).prefix(key) }.forEach { page ->
                val objects =
                    page.versions().filter { it.key() == key }.map {
                        ObjectIdentifier
                            .builder()
                            .key(
                                key,
                            ).versionId(it.versionId())
                            .build()
                    } +
                        page.deleteMarkers().filter { it.key() == key }.map {
                            ObjectIdentifier
                                .builder()
                                .key(
                                    key,
                                ).versionId(it.versionId())
                                .build()
                        }
                objects.chunked(1000).forEach { batch ->
                    val deleted = client.deleteObjects { it.bucket(properties.bucket).delete(Delete.builder().objects(batch).build()) }
                    check(deleted.errors().isEmpty()) { "복구한 백업 일부를 삭제하지 못했습니다" }
                }
            }
        } else {
            client.deleteObject { it.bucket(properties.bucket).key(key) }
        }
    }

    /** 백업 객체를 임시 파일로 받아 [consume]에 넘기고, 끝나면 파일을 지운다(복구). */
    fun <T> withDownload(
        key: String,
        consume: (Path) -> T,
    ): T {
        val file = Files.createTempFile("gscode-restore-", ".dump")
        try {
            client
                .getObject(
                    GetObjectRequest
                        .builder()
                        .bucket(properties.bucket)
                        .key(key)
                        .build(),
                ).use {
                    Files.copy(it, file, StandardCopyOption.REPLACE_EXISTING)
                }
            check(Files.size(file) > 0) { "받은 백업이 비어 있습니다" }
            return consume(file)
        } finally {
            Files.deleteIfExists(file)
        }
    }

    private fun request(key: String): PutObjectRequest.Builder =
        PutObjectRequest.builder().bucket(properties.bucket).key(key).apply {
            if (properties.kmsKeyId.isNotBlank()) {
                serverSideEncryption(ServerSideEncryption.AWS_KMS)
                ssekmsKeyId(properties.kmsKeyId)
            } else if (properties.endpoint.isBlank()) {
                serverSideEncryption(ServerSideEncryption.AES256)
            }
        }

    private fun key(operation: RunningOperation): String =
        if (properties.mode == "app-db") {
            "stopped/${operation.appId}/${operation.startedEventId}.dump"
        } else {
            "backup/${operation.appId}/${KEY_TIME.format(operation.startedAt)}.dump"
        }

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
