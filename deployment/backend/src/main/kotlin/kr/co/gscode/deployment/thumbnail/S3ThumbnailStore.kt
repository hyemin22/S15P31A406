package kr.co.gscode.deployment.thumbnail

import kr.co.gscode.common.rules.RuleStorageProperties
import kr.co.gscode.common.rules.S3RuleStore
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.NoSuchKeyException
import software.amazon.awssdk.services.s3.model.PutObjectRequest

/**
 * 썸네일을 가이드 버킷의 `thumbnails/` 아래에 둡니다. 버킷 설정은 규칙 묶음(`gscode.rules`)과 같습니다.
 * 가이드 버킷은 비공개이고 배포 플랫폼 Pod Identity에 읽기·쓰기 권한이 있으며, `thumbnails/` 삭제 권한은 Terraform(s3.tf)으로 더합니다.
 * 정적 앱 버킷은 Jenkins만 올리고 VPC 엔드포인트로 익명 읽기가 되므로 쓰지 않습니다.
 */
@Component
class S3ThumbnailStore(
    private val properties: RuleStorageProperties,
    clientFactory: (RuleStorageProperties) -> S3Client = S3RuleStore::createClient,
) : ThumbnailStore {
    private val log = LoggerFactory.getLogger(javaClass)
    private val client: S3Client by lazy { clientFactory(properties) }

    override val isEnabled: Boolean
        get() = properties.bucket.isNotBlank()

    override fun put(
        key: String,
        bytes: ByteArray,
        contentType: String,
    ) = call("올리지", key) {
        client.putObject(
            PutObjectRequest
                .builder()
                .bucket(properties.bucket)
                .key(key)
                .contentType(contentType)
                .build(),
            RequestBody.fromBytes(bytes),
        )
        Unit
    }

    override fun open(key: String): ThumbnailObject? =
        call("읽지", key) {
            try {
                val stream =
                    client.getObject(
                        GetObjectRequest
                            .builder()
                            .bucket(properties.bucket)
                            .key(key)
                            .build(),
                    )
                ThumbnailObject(stream, stream.response().contentLength())
            } catch (_: NoSuchKeyException) {
                null
            }
        }

    override fun delete(key: String) =
        call("지우지", key) {
            client.deleteObject(
                DeleteObjectRequest
                    .builder()
                    .bucket(properties.bucket)
                    .key(key)
                    .build(),
            )
            Unit
        }

    private fun <T> call(
        action: String,
        key: String,
        body: () -> T,
    ): T {
        if (!isEnabled) {
            log.error("썸네일 버킷 설정(RULES_BUCKET)이 없어 썸네일을 {} 못했습니다. key={}", action, key)
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        }
        return try {
            body()
        } catch (e: SdkException) {
            log.error("썸네일을 {} 못했습니다. bucket={} key={}", action, properties.bucket, key, e)
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        }
    }
}
