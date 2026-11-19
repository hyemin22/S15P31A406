package kr.co.gscode.deployment.thumbnail

import kr.co.gscode.common.rules.RuleStorageProperties
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.junit.jupiter.api.Test
import software.amazon.awssdk.core.ResponseInputStream
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.core.sync.ResponseTransformer
import software.amazon.awssdk.http.AbortableInputStream
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.S3ServiceClientConfiguration
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3.model.DeleteObjectResponse
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.GetObjectResponse
import software.amazon.awssdk.services.s3.model.NoSuchKeyException
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.PutObjectResponse
import software.amazon.awssdk.services.s3.model.S3Exception
import java.io.ByteArrayInputStream
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** 썸네일 저장소 단위 테스트입니다. S3는 객체를 메모리에 둔 가짜 클라이언트로 바꿉니다. */
class S3ThumbnailStoreTest {
    private val s3 = InMemoryS3()
    private val store = S3ThumbnailStore(RuleStorageProperties(bucket = "gscode-guides")) { s3 }

    @Test
    fun `가이드 버킷에 형식과 함께 올리고 읽고 지운다`() {
        store.put("thumbnails/1/manual-a.png", byteArrayOf(1, 2), "image/png")

        assertEquals("image/png", s3.contentTypes["thumbnails/1/manual-a.png"])
        val image = checkNotNull(store.open("thumbnails/1/manual-a.png"))
        assertEquals(2, image.length)
        assertContentEquals(byteArrayOf(1, 2), image.stream.use { it.readAllBytes() })

        store.delete("thumbnails/1/manual-a.png")
        assertNull(store.open("thumbnails/1/manual-a.png"))
        assertEquals(setOf("gscode-guides"), s3.buckets)
    }

    @Test
    fun `S3가 실패하면 외부 연동 실패로 알린다`() {
        s3.fail = true

        val error = assertFailsWith<BusinessException> { store.put("thumbnails/1/a.png", byteArrayOf(1), "image/png") }
        assertEquals(ErrorCode.EXTERNAL_SYSTEM_ERROR, error.errorCode)
    }

    @Test
    fun `버킷 설정이 없으면 S3를 부르지 않고 거절한다`() {
        val disabled = S3ThumbnailStore(RuleStorageProperties()) { error("클라이언트를 만들면 안 됩니다.") }

        assertEquals(false, disabled.isEnabled)
        assertFailsWith<BusinessException> { disabled.open("thumbnails/1/a.png") }
    }

    /** PutObject·GetObject·DeleteObject만 흉내 냅니다. */
    private class InMemoryS3 : S3Client {
        val objects = mutableMapOf<String, ByteArray>()
        val contentTypes = mutableMapOf<String, String>()
        val buckets = mutableSetOf<String>()
        var fail = false

        override fun putObject(
            request: PutObjectRequest,
            body: RequestBody,
        ): PutObjectResponse {
            check()
            buckets += request.bucket()
            objects[request.key()] = body.contentStreamProvider().newStream().readAllBytes()
            contentTypes[request.key()] = request.contentType()
            return PutObjectResponse.builder().build()
        }

        override fun getObject(request: GetObjectRequest): ResponseInputStream<GetObjectResponse> =
            getObject(request, ResponseTransformer.toInputStream())

        override fun <T> getObject(
            request: GetObjectRequest,
            transformer: ResponseTransformer<GetObjectResponse, T>,
        ): T {
            check()
            buckets += request.bucket()
            val bytes = objects[request.key()] ?: throw NoSuchKeyException.builder().message("없음").build()
            val response = GetObjectResponse.builder().contentLength(bytes.size.toLong()).build()
            return transformer.transform(response, AbortableInputStream.create(ByteArrayInputStream(bytes)))
        }

        override fun deleteObject(request: DeleteObjectRequest): DeleteObjectResponse {
            check()
            buckets += request.bucket()
            objects.remove(request.key())
            return DeleteObjectResponse.builder().build()
        }

        private fun check() {
            if (fail) {
                throw S3Exception
                    .builder()
                    .message("실패")
                    .statusCode(500)
                    .build()
            }
        }

        override fun serviceName(): String = "s3"

        override fun close() = Unit

        override fun serviceClientConfiguration(): S3ServiceClientConfiguration = throw UnsupportedOperationException()
    }
}
