package kr.co.gscode.deployment.datalake

import kr.co.gscode.deployment.datasource.domain.ObjectStorageLocation
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class UploadQuotaTest {
    private val jsonMapper = JsonMapper.builder().build()
    private val bucket = "gscode-data-1"
    private val reports = ObjectStorageLocation(bucket, "objects/reports/")
    private val upload = ObjectStorageLocation(bucket, "objects/upload/")
    private val photos = ObjectStorageLocation(bucket, "objects/photos/")
    private val clock =
        object : Clock() {
            override fun getZone() = ZoneOffset.UTC

            override fun withZone(zone: ZoneId?) = this

            override fun instant(): Instant = Instant.parse("2026-11-03T05:00:00Z")
        }

    @Test
    fun `용량·하루 업로드 수·파일 수 중 하나라도 넘은 폴더만 업로드를 막는다`() {
        val usage =
            mapOf(
                reports to FolderUsage(bytes = 2 * GB, files = 10, uploadsToday = 1),
                upload to FolderUsage(bytes = 1024, files = 1000, uploadsToday = 1000),
                photos to FolderUsage(bytes = 1024, files = 9_999, uploadsToday = 999),
            )
        val policy = RecordingPolicy()
        val since = mutableListOf<Instant>()
        val quota = quota({ location, from -> usage.getValue(location).also { since += from } }, policy, listOf(reports, upload, photos))

        assertEquals(setOf(reports, upload), quota.check())
        assertEquals(
            listOf("arn:aws:s3:::gscode-data-1/objects/reports/*", "arn:aws:s3:::gscode-data-1/objects/upload/*"),
            resources(policy.document),
        )
        assertEquals(Instant.parse("2026-11-02T15:00:00Z"), since.first(), "오늘은 한국 시간 0시부터입니다.")

        // 바뀐 것이 없으면 정책 버전을 새로 만들지 않습니다.
        quota.check()
        assertEquals(1, policy.replaced)
    }

    @Test
    fun `막을 폴더가 없으면 없는 경로 하나만 거부하고, 회사 데이터 버킷 밖은 세지 않는다`() {
        val other = ObjectStorageLocation("other-bucket", "x/")
        val policy = RecordingPolicy()
        val quota =
            quota({ location, _ ->
                if (location ==
                    other
                ) {
                    error("세면 안 됩니다")
                } else {
                    FolderUsage(0, 0, 0)
                }
            }, policy, listOf(reports, other))

        assertEquals(emptySet(), quota.check())
        assertEquals(listOf("arn:aws:s3:::gscode-data-1/${UploadQuota.NONE}"), resources(policy.document))
    }

    @Test
    fun `한 폴더라도 세지 못하면 정책을 바꾸지 않는다`() {
        val policy = RecordingPolicy()
        val quota =
            quota({ location, _ ->
                if (location ==
                    upload
                ) {
                    error("S3 오류")
                } else {
                    FolderUsage(2 * GB, 1, 1)
                }
            }, policy, listOf(reports, upload))

        assertFailsWith<IllegalStateException> { quota.check() }
        assertEquals(0, policy.replaced)
    }

    @Test
    fun `막을 폴더가 너무 많아 정책이 상한을 넘으면 버킷 전체의 업로드를 막는다`() {
        val folders = (1..200).map { ObjectStorageLocation(bucket, "objects/team-$it/uploads/") }
        val policy = RecordingPolicy()
        quota({ _, _ -> FolderUsage(2 * GB, 1, 1) }, policy, folders).check()

        assertEquals(listOf("arn:aws:s3:::gscode-data-1/*"), resources(policy.document))
        assertTrue(policy.document.length <= UploadQuota.MAX_LENGTH)
    }

    @Test
    fun `샘플 앱별 공간이 너무 많아 정책이 상한을 넘으면 앱별 공간 아래 업로드만 막는다`() {
        val folders = (1..200).map { ObjectStorageLocation(bucket, "apps/app-$it/objects/") }
        val policy = RecordingPolicy()
        UploadQuota(
            { _, _, _, _ -> FolderUsage(2 * GB, 1, 1) },
            policy,
            bucket,
            folderBytes = GB,
            dailyUploads = 1000,
            maxFiles = 10_000,
            folders = { folders },
            label = "개발용 샘플 앱별 공간",
            fallbackPrefix = "apps/",
            jsonMapper = jsonMapper,
            clock = clock,
        ).check()

        assertEquals(listOf("arn:aws:s3:::gscode-data-1/apps/*"), resources(policy.document))
    }

    private fun quota(
        measure: (ObjectStorageLocation, Instant) -> FolderUsage,
        policy: UploadBlockPolicy,
        folders: List<ObjectStorageLocation>,
    ) = UploadQuota(
        { location, since, _, _ -> measure(location, since) },
        policy,
        bucket,
        folderBytes = GB,
        dailyUploads = 1000,
        maxFiles = 10_000,
        folders = { folders },
        jsonMapper = jsonMapper,
        clock = clock,
    )

    private fun resources(document: String): List<String> =
        jsonMapper
            .readTree(document)
            .get("Statement")
            .get(0)
            .get("Resource")
            .toList()
            .map { it.asString() }

    /** 처음에는 Terraform이 넣은 문서(없는 경로 거부)입니다. */
    private inner class RecordingPolicy : UploadBlockPolicy {
        var document: String =
            """{"Version":"2012-10-17","Statement":[{"Sid":"BlockFullUploadFolders","Effect":"Deny","Action":"s3:PutObject",""" +
                """"Resource":["arn:aws:s3:::gscode-data-1/${UploadQuota.NONE}"]}]}"""
        var replaced = 0

        override fun current(): String = document

        override fun replace(document: String) {
            this.document = document
            replaced += 1
        }
    }

    private companion object {
        const val GB = 1024L * 1024L * 1024L
    }
}
