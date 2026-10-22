package kr.co.gscode.deployment.staticfile

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.junit.jupiter.api.Test
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.S3ServiceClientConfiguration
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response
import software.amazon.awssdk.services.s3.model.S3Error
import software.amazon.awssdk.services.s3.model.S3Object
import java.util.TreeSet
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 정적 앱 파일 삭제(PROJ-09) 단위 테스트입니다. S3는 키를 메모리에 둔 가짜 클라이언트로 바꿉니다. */
class S3StaticFileStoreTest {
    private val s3 = InMemoryS3()
    private val properties = StaticFileProperties(bucket = "gscode-static")
    private val store = S3StaticFileStore(properties) { s3 }

    @Test
    fun `앱 디렉터리 아래 파일만 1000개씩 나눠 모두 지운다`() {
        repeat(2500) { s3.keys += "sales-4/sha256-${"a".repeat(64)}/assets/file-$it.js" }
        s3.keys += "sales-40/sha256-${"b".repeat(64)}/index.html"
        s3.keys += "sales-4.txt"

        val deleted = store.deleteDirectory("sales-4")

        assertEquals(2500, deleted)
        assertEquals(listOf(1000, 1000, 500), s3.deleteBatches)
        assertEquals(setOf("sales-40/sha256-${"b".repeat(64)}/index.html", "sales-4.txt"), s3.keys.toSet())
        assertTrue(s3.listRequests.all { it.bucket() == "gscode-static" && it.prefix() == "sales-4/" })
    }

    @Test
    fun `지울 파일이 없으면 0을 돌려주고 삭제를 부르지 않는다`() {
        assertEquals(0, store.deleteDirectory("sales-4/"))
        assertEquals(emptyList(), s3.deleteBatches)
    }

    @Test
    fun `일부를 지우지 못하면 외부 연동 실패로 알린다`() {
        s3.keys += "sales-4/index.html"
        s3.failKeys += "sales-4/index.html"

        val error = assertFailsWith<BusinessException> { store.deleteDirectory("sales-4") }
        assertEquals(ErrorCode.EXTERNAL_SYSTEM_ERROR, error.errorCode)
    }

    @Test
    fun `버킷 설정이 없으면 S3를 부르지 않는다`() {
        val disabled = S3StaticFileStore(StaticFileProperties()) { error("클라이언트를 만들면 안 됩니다.") }

        assertEquals(0, disabled.deleteDirectory("sales-4"))
    }

    @Test
    fun `버킷 전체나 상위 경로는 지우지 않는다`() {
        assertFailsWith<IllegalArgumentException> { store.deleteDirectory(" ") }
        assertFailsWith<IllegalArgumentException> { store.deleteDirectory("sales-4/../other") }
    }

    /** ListObjectsV2(이어 읽기 토큰)와 DeleteObjects만 흉내 냅니다. */
    private class InMemoryS3 : S3Client {
        val keys = TreeSet<String>()
        val failKeys = mutableSetOf<String>()
        val listRequests = mutableListOf<ListObjectsV2Request>()
        val deleteBatches = mutableListOf<Int>()

        override fun listObjectsV2(request: ListObjectsV2Request): ListObjectsV2Response {
            listRequests += request
            val matched =
                keys.filter {
                    it.startsWith(request.prefix()) &&
                        (request.continuationToken() == null || it > request.continuationToken())
                }
            val page = matched.take(request.maxKeys())
            val truncated = matched.size > page.size
            return ListObjectsV2Response
                .builder()
                .contents(page.map { S3Object.builder().key(it).build() })
                .isTruncated(truncated)
                .nextContinuationToken(if (truncated) page.last() else null)
                .build()
        }

        override fun deleteObjects(request: DeleteObjectsRequest): DeleteObjectsResponse {
            val requested = request.delete().objects().map { it.key() }
            deleteBatches += requested.size
            val failed = requested.filter { it in failKeys }
            keys.removeAll((requested - failed.toSet()).toSet())
            return DeleteObjectsResponse
                .builder()
                .errors(
                    failed.map {
                        S3Error
                            .builder()
                            .key(it)
                            .code("AccessDenied")
                            .build()
                    },
                ).build()
        }

        override fun serviceName(): String = "s3"

        override fun close() = Unit

        override fun serviceClientConfiguration(): S3ServiceClientConfiguration = throw UnsupportedOperationException()
    }
}
