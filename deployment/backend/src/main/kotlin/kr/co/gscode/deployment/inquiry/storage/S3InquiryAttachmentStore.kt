package kr.co.gscode.deployment.inquiry.storage

import kr.co.gscode.common.rules.RuleStorageProperties
import kr.co.gscode.common.rules.S3RuleStore
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.NoSuchKeyException
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import java.io.InputStream

/**
 * 문의 첨부를 가이드 버킷의 `inquiries/` 아래에 둡니다. 버킷 설정은 썸네일 · 규칙 묶음(`gscode.rules`)과 같고,
 * 배포 플랫폼 Pod Identity의 공통 읽기 · 쓰기 권한으로 올리고 읽습니다. `inquiries/` 삭제 권한은 없어 지우지 않습니다.
 */
@Component
class S3InquiryAttachmentStore(
    private val properties: RuleStorageProperties,
    clientFactory: (RuleStorageProperties) -> S3Client = S3RuleStore::createClient,
) : InquiryAttachmentStore {
    private val log = LoggerFactory.getLogger(javaClass)
    private val client: S3Client by lazy { clientFactory(properties) }

    override val isEnabled: Boolean
        get() = properties.bucket.isNotBlank()

    override fun put(
        key: String,
        content: InputStream,
        size: Long,
        contentType: String,
    ) = call("올리지", key) {
        client.putObject(
            PutObjectRequest
                .builder()
                .bucket(properties.bucket)
                .key(key)
                .contentType(contentType)
                .contentLength(size)
                .build(),
            RequestBody.fromInputStream(content, size),
        )
        Unit
    }

    override fun open(key: String): InputStream? =
        call("읽지", key) {
            try {
                client.getObject(
                    GetObjectRequest
                        .builder()
                        .bucket(properties.bucket)
                        .key(key)
                        .build(),
                )
            } catch (_: NoSuchKeyException) {
                null
            }
        }

    private fun <T> call(
        action: String,
        key: String,
        body: () -> T,
    ): T {
        if (!isEnabled) {
            log.error("문의 첨부 버킷 설정(RULES_BUCKET)이 없어 첨부를 {} 못했습니다. key={}", action, key)
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        }
        return try {
            body()
        } catch (e: SdkException) {
            log.error("문의 첨부를 {} 못했습니다. bucket={} key={}", action, properties.bucket, key, e)
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        }
    }
}
