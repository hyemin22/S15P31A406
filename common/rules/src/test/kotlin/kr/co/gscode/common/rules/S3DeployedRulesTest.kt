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
import kotlin.test.assertNull

/** 로컬 E2E와 같은 SeaweedFS에서 지금 규칙을 올리고 덮어쓰며 목록에서 빠진 파일을 지우는지 확인합니다. 기존 로컬 볼륨은 쓰지 않습니다. */
@Testcontainers
class S3DeployedRulesTest {
    @Test
    fun `SeaweedFS의 rules 아래에 올리고 다시 올리면 덮어쓰며 빠진 파일은 지운다`() {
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
            val rules = DeployedRules(store, mapper)
            val files = TestRuleFiles.git()
            rules.upload(files, "first", Instant.parse("2026-11-03T00:00:00Z"))
            assertEquals(files.size + 1, store.keys(DeployedRules.PREFIX).size)

            rules.upload(files.drop(1), "second", Instant.parse("2026-11-03T00:01:00Z"))
            val loaded = checkNotNull(rules.load())
            assertEquals("second", loaded.manifest.commitSha)
            assertEquals(files.size - 1, loaded.rules.size)
            assertEquals(files.size, store.keys(DeployedRules.PREFIX).size)
            assertNull(store.read("${DeployedRules.PREFIX}${files.first().path}"))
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
