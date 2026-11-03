package kr.co.gscode.deployment.plugin

import kr.co.gscode.common.rules.RuleStorageProperties
import org.junit.jupiter.api.Test
import software.amazon.awssdk.core.ResponseInputStream
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.GetObjectResponse
import tools.jackson.databind.json.JsonMapper
import java.io.ByteArrayInputStream
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails

class S3LauncherInstallerStoreTest {
    private val mapper = JsonMapper.builder().build()
    private val hash = "a".repeat(64)
    private val base = "launchers/production/1.0.0/$hash"
    private val exe = byteArrayOf(1, 2, 3)
    private val objects = mutableMapOf<String, ByteArray>()
    private val requested = mutableListOf<String>()
    private var expectedBucket = "guides-test"
    private val client =
        object : S3Client {
            override fun serviceName() = "s3"

            override fun close() = Unit

            override fun getObject(request: GetObjectRequest): ResponseInputStream<GetObjectResponse> {
                assertEquals(expectedBucket, request.bucket())
                requested += request.key()
                val data = checkNotNull(objects[request.key()])
                return ResponseInputStream(
                    GetObjectResponse.builder().contentLength(data.size.toLong()).build(),
                    ByteArrayInputStream(data),
                )
            }
        }
    private val store = S3LauncherInstallerStore(RuleStorageProperties(bucket = "guides-test"), mapper) { client }

    private fun fixture() {
        objects["$base/release.json"] =
            mapper.writeValueAsBytes(
                mapOf(
                    "launcherVersion" to "1.0.0",
                    "sourceSha256" to hash,
                    "exeKey" to "$base/GSCode-Setup-1.0.0.exe",
                    "metadataKey" to "$base/GSCode-Setup-1.0.0.json",
                    "sha256" to PluginBundleService.sha256(exe),
                ),
            )
        objects["$base/GSCode-Setup-1.0.0.exe"] = exe
        objects["$base/GSCode-Setup-1.0.0.json"] = "{}".toByteArray()
    }

    @Test
    fun readsOnlyCompleteMatchingReleaseInGuidesBucket() {
        fixture()
        assertContentEquals(exe, store.get("1.0.0", hash).executable)
        assertEquals("$base/release.json", requested.first())
        objects.remove("$base/release.json")
        requested.clear()
        assertFails { store.get("1.0.0", hash) }
        assertEquals(listOf("$base/release.json"), requested)
    }

    @Test
    fun usesDedicatedBucketWithoutChangingRulesBucket() {
        fixture()
        expectedBucket = "launcher-test"
        val properties = RuleStorageProperties(bucket = "guides-test")
        val dedicated = S3LauncherInstallerStore(properties, mapper, bucket = expectedBucket) { client }
        assertContentEquals(exe, dedicated.get("1.0.0", hash).executable)
        assertEquals("guides-test", properties.bucket)
    }

    @Test
    fun rejectsCorruptionOversizeAndUntrustedPaths() {
        fixture()
        objects["$base/GSCode-Setup-1.0.0.exe"] = byteArrayOf(9)
        assertFails { store.get("1.0.0", hash) }
        fixture()
        objects["$base/GSCode-Setup-1.0.0.json"] = ByteArray(16385)
        assertFails { store.get("1.0.0", hash) }
        requested.clear()
        assertFails { store.get("../1.0.0", hash) }
        assertEquals(emptyList(), requested)
    }
}
