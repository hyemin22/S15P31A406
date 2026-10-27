package kr.co.gscode.deployment.rules

import kr.co.gscode.common.rules.RuleStorageProperties
import kr.co.gscode.common.rules.S3RuleStore
import org.junit.jupiter.api.Test
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.images.builder.Transferable
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName
import software.amazon.awssdk.core.sync.RequestBody
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 실제 SeaweedFS의 S3 인증·객체 읽기와 규칙 응답까지 검증합니다. 기존 로컬 볼륨은 쓰지 않습니다. */
@Testcontainers
class S3RuleStoreTest {
    @Test
    fun `비공개 SeaweedFS에서 규칙을 읽고 익명 접근과 큰 파일을 거절한다`() {
        val properties =
            RuleStorageProperties(
                bucket = "gscode-rules-test",
                endpoint = "http://${seaweed.host}:${seaweed.getMappedPort(8333)}",
                accessKey = "test-access",
                secretKey = "test-secret",
                refreshInterval = Duration.ZERO,
            )
        S3RuleStore.createClient(properties).use { client ->
            client.createBucket { it.bucket(properties.bucket) }
            val fixture = FakeRuleStore()
            fixture.objects.forEach { (key, value) ->
                client.putObject({ it.bucket(properties.bucket).key(key) }, RequestBody.fromString(value))
            }
            S3RuleStore(properties).use { store ->
                val service = RuleService(store, JsonMapper.builder().findAndAddModules().build(), properties)
                val fullstack = Regex("^app_types: \\[.*fullstack.*]", RegexOption.MULTILINE)
                val fullstackRules =
                    fixture.objects
                        .filterKeys { it.endsWith(".md") }
                        .values
                        .count { fullstack.containsMatchIn(it) }
                assertEquals(fullstackRules, service.list("fullstack").rules.size)
                assertEquals("G-01", service.get("G-01", "policy-test").ruleId)
                assertNull(store.read("missing.json"))
                client.putObject(
                    { it.bucket(properties.bucket).key("large") },
                    RequestBody.fromBytes(
                        ByteArray(
                            S3RuleStore.MAX_FILE_BYTES + 1,
                        ),
                    ),
                )
                assertFailsWith<IllegalStateException> { store.read("large") }
            }
            val anonymous =
                HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create("${properties.endpoint}/${properties.bucket}/current.json")).GET().build(),
                    HttpResponse.BodyHandlers.discarding(),
                )
            assertTrue(anonymous.statusCode() in setOf(401, 403))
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
