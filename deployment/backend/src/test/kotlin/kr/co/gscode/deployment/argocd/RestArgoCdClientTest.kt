package kr.co.gscode.deployment.argocd

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withException
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient
import tools.jackson.databind.json.JsonMapper
import java.io.IOException
import java.time.Duration
import java.time.OffsetDateTime
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RestArgoCdClientTest {
    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val client = RestArgoCdClient(ArgoCdProperties(BASE_URL, TOKEN), builder)
    private val jsonMapper = JsonMapper.builder().build()

    @Test
    fun `Application의 동기화 상태와 리비전, 헬스 상태를 읽는다`() {
        server
            .expect(requestTo("$BASE_URL/api/v1/applications/oil-stock-3-routing"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("Authorization", "Bearer $TOKEN"))
            .andRespond(
                withSuccess(
                    """{"metadata": {"name": "oil-stock-3-routing"},
                        "status": {"sync": {"status": "Synced", "revision": "abc123"}, "health": {"status": "Healthy"}, "resources": []}}""",
                    MediaType.APPLICATION_JSON,
                ),
            )

        assertEquals(ArgoApplication("Synced", "abc123", "Healthy"), client.findApplication("oil-stock-3-routing"))
        server.verify()
    }

    @Test
    fun `없거나 읽을 권한이 없는 Application은 null이다`() {
        server.expect(requestTo("$BASE_URL/api/v1/applications/missing")).andRespond(withStatus(HttpStatus.NOT_FOUND))
        server.expect(requestTo("$BASE_URL/api/v1/applications/hidden")).andRespond(withStatus(HttpStatus.FORBIDDEN))

        assertNull(client.findApplication("missing"))
        assertNull(client.findApplication("hidden"))
    }

    @Test
    fun `Argo CD 오류나 네트워크 오류, 설정이 없으면 ERR-COMMON-07이다`() {
        server.expect(requestTo("$BASE_URL/api/v1/applications/a")).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR))
        server.expect(requestTo("$BASE_URL/api/v1/applications/a")).andRespond(withException(IOException("연결 실패")))
        repeat(2) {
            val error = assertFailsWith<BusinessException> { client.findApplication("a") }
            assertEquals(ErrorCode.EXTERNAL_SYSTEM_ERROR, error.errorCode)
        }

        val disabled = RestArgoCdClient(ArgoCdProperties(), RestClient.builder())
        assertFalse(disabled.isEnabled)
        assertFailsWith<BusinessException> { disabled.findApplication("a") }
    }

    @Test
    fun `새로 고침은 실패해도 예외를 던지지 않는다`() {
        server.expect(requestTo("$BASE_URL/api/v1/applications/a?refresh=normal")).andRespond(withStatus(HttpStatus.FORBIDDEN))
        server.expect(requestTo("$BASE_URL/api/v1/applications/a?refresh=normal")).andRespond(withException(IOException("연결 실패")))

        repeat(2) { client.refresh("a") }
        server.verify()
    }

    @Test
    fun `마지막 동기화 작업의 결과와 리비전을 읽는다`() {
        server
            .expect(requestTo("$BASE_URL/api/v1/applications/a-r1"))
            .andRespond(
                withSuccess(
                    """{"status": {"sync": {"status": "OutOfSync", "revision": "c2"}, "health": {"status": "Missing"},
                        "operationState": {"phase": "Failed", "message": "one or more synchronization tasks completed unsuccessfully",
                                           "startedAt": "2026-11-02T01:00:00Z", "syncResult": {"revision": "c2"}}}}""",
                    MediaType.APPLICATION_JSON,
                ),
            )

        val application = client.findApplication("a-r1")

        assertEquals(
            ArgoApplication(
                "OutOfSync",
                "c2",
                "Missing",
                "Failed",
                "c2",
                OffsetDateTime.parse("2026-11-02T01:00:00Z"),
                "one or more synchronization tasks completed unsuccessfully",
            ),
            application,
        )
        assertTrue(checkNotNull(application).isOperationFailed)
    }

    @Test
    fun `리소스 트리에서 Job이 만들지 않은 앱 pod의 이미지 받기 실패와 반복 재시작만 찾는다`() {
        server
            .expect(requestTo("$BASE_URL/api/v1/applications/a-r1/resource-tree"))
            .andRespond(
                withSuccess(
                    """{"nodes": [
                         {"kind": "Pod", "name": "a-r1-migrate-x", "parentRefs": [{"kind": "Job", "name": "a-r1-migrate"}],
                          "info": [{"name": "Status Reason", "value": "CrashLoopBackOff"}]},
                         {"kind": "Pod", "name": "a-r1-web-1", "parentRefs": [{"kind": "ReplicaSet", "name": "a-r1"}],
                          "info": [{"name": "Status Reason", "value": "ImagePullBackOff"}, {"name": "Containers", "value": "0/1"}]},
                         {"kind": "Pod", "name": "a-r1-web-2", "parentRefs": [{"kind": "ReplicaSet", "name": "a-r1"}],
                          "info": [{"name": "Status Reason", "value": "ContainerCreating"}]},
                         {"kind": "Pod", "name": "a-r1-web-3", "parentRefs": [{"kind": "ReplicaSet", "name": "a-r1"}],
                          "info": [{"name": "Status Reason", "value": "CrashLoopBackOff"}]}]}""",
                    MediaType.APPLICATION_JSON,
                ),
            )

        assertEquals(
            listOf(PodProblem("a-r1-web-1", "ImagePullBackOff"), PodProblem("a-r1-web-3", "CrashLoopBackOff")),
            client.findPodProblems("a-r1"),
        )
    }

    @Test
    fun `리소스 트리에서 Job의 마지막 pod를 찾아 migrate 컨테이너의 시작·종료 시각과 종료 코드를 읽는다`() {
        server
            .expect(requestTo("$BASE_URL/api/v1/applications/a-r1/resource-tree"))
            .andRespond(
                withSuccess(
                    """{"nodes": [
                         {"kind": "Pod", "namespace": "app-3", "name": "a-r1-migrate-old", "createdAt": "2026-10-29T01:00:00Z",
                          "parentRefs": [{"kind": "Job", "name": "a-r1-migrate"}]},
                         {"kind": "Pod", "namespace": "app-3", "name": "a-r1-migrate-new", "createdAt": "2026-10-29T02:00:00Z",
                          "parentRefs": [{"kind": "Job", "name": "a-r1-migrate"}]},
                         {"kind": "Pod", "namespace": "app-3", "name": "a-r1-web", "createdAt": "2026-10-29T03:00:00Z",
                          "parentRefs": [{"kind": "ReplicaSet", "name": "a-r1"}]}]}""",
                    MediaType.APPLICATION_JSON,
                ),
            )
        val pod =
            """{"status": {"initContainerStatuses": [{"name": "migrate", "state": {"terminated": {"exitCode": 0,
                 "startedAt": "2026-10-29T02:00:05Z", "finishedAt": "2026-10-29T02:00:47Z"}}}],
               "containerStatuses": [{"name": "size-guard", "state": {"running": {"startedAt": "2026-10-29T02:00:48Z"}}}]}}"""
        server
            .expect(
                requestTo(
                    "$BASE_URL/api/v1/applications/a-r1/resource?namespace=app-3&resourceName=a-r1-migrate-new&version=v1&kind=Pod&group=",
                ),
            ).andRespond(withSuccess(jsonMapper.writeValueAsString(mapOf("manifest" to pod)), MediaType.APPLICATION_JSON))

        val state = assertNotNull(client.findJobContainer("a-r1", "a-r1-migrate", "migrate"))

        assertEquals("a-r1-migrate-new", state.podName)
        assertEquals("app-3", state.namespace)
        assertEquals(0, state.exitCode)
        assertEquals(Duration.ofSeconds(42), state.duration)
        server.verify()
    }

    @Test
    fun `Job이 없거나 읽지 못하면 null이다`() {
        server
            .expect(
                requestTo("$BASE_URL/api/v1/applications/a-r1/resource-tree"),
            ).andRespond(withSuccess("""{"nodes": []}""", MediaType.APPLICATION_JSON))
        server.expect(requestTo("$BASE_URL/api/v1/applications/a-r1/resource-tree")).andRespond(withStatus(HttpStatus.FORBIDDEN))

        assertNull(client.findJobContainer("a-r1", "a-r1-migrate", "migrate"))
        assertNull(client.findJobContainer("a-r1", "a-r1-migrate", "migrate"))
    }

    @Test
    fun `로그는 줄마다 온 JSON의 내용을 잇고, 권한이 없으면 null이다`() {
        val logsUrl = "$BASE_URL/api/v1/applications/a-r1/logs?namespace=app-3&podName=p1&container=migrate&tailLines=100&follow=false"
        server
            .expect(requestTo(logsUrl))
            .andRespond(
                withSuccess(
                    """{"result": {"content": "Migrating schema to version 2", "last": false}}""" + "\n" +
                        """{"result": {"content": "ERROR: syntax error", "last": true}}""",
                    MediaType.APPLICATION_JSON,
                ),
            )
        server.expect(requestTo(logsUrl)).andRespond(withStatus(HttpStatus.FORBIDDEN))

        assertEquals("Migrating schema to version 2\nERROR: syntax error", client.readLogs("a-r1", "app-3", "p1", "migrate", 100))
        assertNull(client.readLogs("a-r1", "app-3", "p1", "migrate", 100))
    }

    private companion object {
        const val BASE_URL = "http://argocd.example.com"
        const val TOKEN = "argocd-token"
    }
}
