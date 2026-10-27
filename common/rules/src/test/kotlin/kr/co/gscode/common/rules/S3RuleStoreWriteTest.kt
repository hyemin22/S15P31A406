package kr.co.gscode.common.rules

import org.junit.jupiter.api.Test
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.images.builder.Transferable
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** 로컬 E2E와 같은 SeaweedFS에서 발행·되돌리기·지우기와 같은 버전 덮어쓰기 거절(ifNoneMatch)을 확인합니다. 기존 로컬 볼륨은 쓰지 않습니다. */
@Testcontainers
class S3RuleStoreWriteTest {
    @Test
    fun `SeaweedFS에 묶음을 발행하고 버전 폴더를 나열하며 같은 버전은 덮어쓰지 않고 지난 묶음을 지운다`() {
        val properties =
            RuleStorageProperties(
                bucket = "gscode-rules-write-test",
                endpoint = "http://${seaweed.host}:${seaweed.getMappedPort(8333)}",
                accessKey = "test-access",
                secretKey = "test-secret",
            )
        S3RuleStore.createClient(properties).use { client -> client.createBucket { it.bucket(properties.bucket) } }
        val mapper = JsonMapper.builder().findAndAddModules().build()
        S3RuleStore(properties).use { store ->
            val writer = RuleBundleWriter(store, mapper)
            val bundles = RuleBundles(store, mapper)
            val files = TestRuleFiles.git()
            writer.publish(files, PolicyManifest("policy-v1.0", emptyList(), checkRef = "policy-v1.0"))
            writer.publish(files, PolicyManifest("policy-v1.1", emptyList(), checkRef = "policy-v1.0", basedOn = "policy-v1.0"))

            assertEquals(listOf("policy-v1.0", "policy-v1.1"), store.versionNames().sorted())
            assertEquals("policy-v1.1", bundles.currentVersion())
            assertFailsWith<RuleObjectExistsException> { store.create("policies/policy-v1.1/manifest.json", "{}".toByteArray()) }
            assertEquals("policy-v1.1", checkNotNull(bundles.manifest("policy-v1.1")).policySetVersion)

            writer.activate("policy-v1.0")
            assertEquals("policy-v1.0", bundles.currentVersion())

            writer.delete("policy-v1.1", 1L, Instant.parse("2026-10-27T03:00:00Z"))
            assertEquals(listOf(RuleBundles.tombstoneKey("policy-v1.1")), store.keys("policies/policy-v1.1/"))
            assertEquals(null, bundles.manifest("policy-v1.1"))
            assertEquals(listOf("policy-v1.0", "policy-v1.1"), store.versionNames().sorted())
        }
    }

    companion object {
        @Container
        @JvmField
        val seaweed =
            GenericContainer(DockerImageName.parse("chrislusf/seaweedfs:4.48"))
                .withExposedPorts(8333)
                .withCopyToContainer(
                    Transferable.of(
                        """{"identities":[{"name":"test","credentials":[{"accessKey":"test-access","secretKey":"test-secret"}],"actions":["Admin","Read","Write","List"]}]}""",
                    ),
                    "/etc/test-s3.json",
                ).withCommand("server", "-dir=/data", "-s3", "-s3.port=8333", "-s3.config=/etc/test-s3.json")
                .waitingFor(Wait.forHttp("/healthz").forPort(8333).forStatusCode(200))
    }
}
