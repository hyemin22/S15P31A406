package kr.co.gscode.deployment.datalake

import kr.co.gscode.deployment.datasource.domain.ObjectStorageLocation
import org.junit.jupiter.api.Test
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.ListObjectVersionsRequest
import software.amazon.awssdk.services.s3.model.ListObjectVersionsResponse
import software.amazon.awssdk.services.s3.model.ObjectVersion
import software.amazon.awssdk.services.s3.paginators.ListObjectVersionsIterable
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class S3ObjectStorageUsageTest {
    private val today = Instant.parse("2026-11-02T15:00:00Z")

    private val versions =
        listOf(
            version("objects/reports/a.xml", 100, "2026-11-03T01:00:00Z"),
            version("objects/reports/a.xml", 90, "2026-11-01T01:00:00Z"),
            version("objects/reports/a.xml.bak", 50, "2026-11-03T02:00:00Z"),
            version("objects/reports/b.xml", 30, "2026-11-03T03:00:00Z"),
        )

    @Test
    fun `폴더는 지난 버전까지 용량·파일 수를 세고, 오늘 생긴 버전을 업로드로 센다`() {
        val usage =
            S3ObjectStorageUsage(
                FakeS3(versions),
            ).measure(ObjectStorageLocation("b", "objects/reports/"), today, Long.MAX_VALUE, Long.MAX_VALUE)

        assertEquals(FolderUsage(bytes = 270, files = 4, uploadsToday = 3), usage)
    }

    @Test
    fun `파일 하나는 같은 이름으로 시작하는 다른 파일을 빼고 센다`() {
        val usage =
            S3ObjectStorageUsage(
                FakeS3(versions),
            ).measure(ObjectStorageLocation("b", "objects/reports/a.xml"), today, Long.MAX_VALUE, Long.MAX_VALUE)

        assertEquals(FolderUsage(bytes = 190, files = 2, uploadsToday = 1), usage)
    }

    @Test
    fun `한도에 닿으면 그 쪽에서 그만 센다`() {
        val s3 = FakeS3(versions, pageSize = 2)
        val usage = S3ObjectStorageUsage(s3).measure(ObjectStorageLocation("b", "objects/reports/"), today, Long.MAX_VALUE, 2)

        assertTrue(usage.stoppedEarly)
        assertEquals(1, s3.requests, "다음 쪽을 읽지 않습니다.")
    }

    private fun version(
        key: String,
        size: Long,
        modified: String,
    ) = ObjectVersion
        .builder()
        .key(key)
        .size(size)
        .lastModified(Instant.parse(modified))
        .build()

    private class FakeS3(
        private val all: List<ObjectVersion>,
        private val pageSize: Int = 1000,
    ) : S3Client {
        var requests = 0

        override fun listObjectVersions(request: ListObjectVersionsRequest): ListObjectVersionsResponse {
            requests += 1
            val matched = all.filter { it.key().startsWith(request.prefix().orEmpty()) }
            val from = request.keyMarker()?.toInt() ?: 0
            val to = minOf(from + pageSize, matched.size)
            return ListObjectVersionsResponse
                .builder()
                .versions(matched.subList(from, to))
                .isTruncated(to < matched.size)
                .nextKeyMarker(to.toString())
                .nextVersionIdMarker("v")
                .build()
        }

        override fun listObjectVersionsPaginator(request: ListObjectVersionsRequest) = ListObjectVersionsIterable(this, request)

        override fun serviceName(): String = "s3"

        override fun close() = Unit
    }
}
