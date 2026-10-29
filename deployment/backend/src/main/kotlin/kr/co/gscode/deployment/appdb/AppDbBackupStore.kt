package kr.co.gscode.deployment.appdb

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.S3Configuration
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import software.amazon.awssdk.services.s3.model.ServerSideEncryption
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * 이전 공개 DB의 백업을 둡니다(ADR 0035 6절). 운영 관리 버킷의 `backup/{앱 ID}/db/{DB 이름}.dump`이고,
 * 버킷 수명 주기(`backup/` 90일)가 지웁니다. 배포 플랫폼은 지우지 않습니다.
 */
interface AppDbBackupStore {
    /** [file]을 [key]에 올립니다. 이미 같은 키가 있으면(다시 시도) 덮어쓰지 않고 그 객체를 씁니다. */
    fun put(
        key: String,
        file: Path,
    )

    /** 백업을 임시 파일로 받아 [consume]에 넘기고, 끝나면 지웁니다(롤백 복원). */
    fun <T> withDownload(
        key: String,
        consume: (Path) -> T,
    ): T

    companion object {
        fun key(
            appId: Long,
            databaseName: String,
        ): String = "backup/$appId/db/${AppDbNames.requireDatabaseName(databaseName)}.dump"
    }
}

/** 운영은 Pod Identity로 S3에, 로컬은 SeaweedFS 주소·키로 씁니다. 버킷이 없으면 백업이 필요한 작업이 실패합니다. */
class S3AppDbBackupStore(
    private val properties: AppDbProperties.Backup,
    private val region: String,
) : AppDbBackupStore,
    AutoCloseable {
    private val clientDelegate =
        lazy {
            check(properties.bucket.isNotBlank()) { "앱 DB 백업 버킷(APP_DB_BACKUP_BUCKET)이 설정되지 않았습니다." }
            S3Client
                .builder()
                .region(Region.of(region))
                .apply {
                    if (properties.endpoint.isNotBlank()) {
                        endpointOverride(URI.create(properties.endpoint))
                        forcePathStyle(true)
                        serviceConfiguration(S3Configuration.builder().chunkedEncodingEnabled(false).build())
                        requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                        responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                    }
                    if (properties.accessKey.isNotBlank()) {
                        credentialsProvider(
                            StaticCredentialsProvider.create(AwsBasicCredentials.create(properties.accessKey, properties.secretKey)),
                        )
                    } else {
                        credentialsProvider(DefaultCredentialsProvider.builder().build())
                    }
                }.build()
        }
    private val client by clientDelegate

    override fun put(
        key: String,
        file: Path,
    ) {
        val size = Files.size(file)
        require(size > 0) { "빈 백업은 올리지 않습니다." }
        val request =
            PutObjectRequest
                .builder()
                .bucket(properties.bucket)
                .key(key)
                .ifNoneMatch("*")
                .apply {
                    if (properties.kmsKeyId.isNotBlank()) {
                        serverSideEncryption(ServerSideEncryption.AWS_KMS)
                        ssekmsKeyId(properties.kmsKeyId)
                    } else if (properties.endpoint.isBlank()) {
                        serverSideEncryption(ServerSideEncryption.AES256)
                    }
                }.build()
        try {
            client.putObject(request, RequestBody.fromFile(file))
        } catch (e: S3Exception) {
            // 앞선 시도가 이미 올렸습니다. 같은 DB는 잠긴 뒤 백업하므로 내용이 같습니다.
            if (e.statusCode() != PRECONDITION_FAILED) throw e
        }
        val head = client.headObject { it.bucket(properties.bucket).key(key) }
        check(head.contentLength() > 0) { "올린 백업이 비어 있습니다." }
    }

    override fun <T> withDownload(
        key: String,
        consume: (Path) -> T,
    ): T {
        val file = Files.createTempFile("gscode-app-db-restore-", ".dump")
        try {
            client.getObject { it.bucket(properties.bucket).key(key) }.use { Files.copy(it, file, StandardCopyOption.REPLACE_EXISTING) }
            check(Files.size(file) > 0) { "받은 백업이 비어 있습니다." }
            return consume(file)
        } finally {
            Files.deleteIfExists(file)
        }
    }

    override fun close() {
        if (clientDelegate.isInitialized()) client.close()
    }

    private companion object {
        const val PRECONDITION_FAILED = 412
    }
}
