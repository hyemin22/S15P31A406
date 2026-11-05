package kr.co.gscode.management.lifecycle

import kr.co.gscode.management.app.FakeDeploymentPlatform
import kr.co.gscode.management.app.client.DeploymentInfoProperties
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.lifecycle.client.DeploymentPendingException
import kr.co.gscode.management.lifecycle.client.DeploymentRejectedException
import kr.co.gscode.management.lifecycle.client.HttpDeploymentRuntimeClient
import kr.co.gscode.management.lifecycle.client.RestartBlocker
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.HttpServerErrorException
import java.time.OffsetDateTime
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 배포 플랫폼 런타임 제어 클라이언트(S15P31A406-237)를 가짜 배포 플랫폼([FakeDeploymentPlatform])으로 확인합니다. */
class HttpDeploymentRuntimeClientTest {
    private val client = HttpDeploymentRuntimeClient(DeploymentInfoProperties(FakeDeploymentPlatform.url, "secret-token"))

    @BeforeEach
    @AfterEach
    fun reset() {
        FakeDeploymentPlatform.reset()
    }

    @Test
    fun `토큰을 붙여 실행 정지·재개, 자원 제거, 심사 취소를 내부 API로 요청한다`() {
        client.setExecution(7, AppEnv.PROD, running = false)
        client.setExecution(7, AppEnv.DEV, running = true)
        client.deleteResources(7)
        client.cancelReview(7, "앱 중단으로 자동 취소: 미사용", null)

        assertEquals(
            listOf(
                FakeDeploymentPlatform.OwnerChange("PUT", 7, """{"env":"PROD","running":false}""", "Bearer secret-token", "execution"),
                FakeDeploymentPlatform.OwnerChange("PUT", 7, """{"env":"DEV","running":true}""", "Bearer secret-token", "execution"),
                FakeDeploymentPlatform.OwnerChange("DELETE", 7, "", "Bearer secret-token", "resources"),
                FakeDeploymentPlatform.OwnerChange(
                    "POST",
                    7,
                    """{"reason":"앱 중단으로 자동 취소: 미사용","actorId":null}""",
                    "Bearer secret-token",
                    "publish-requests/cancel",
                ),
            ),
            FakeDeploymentPlatform.runtimeCalls,
        )
    }

    @Test
    fun `배포 플랫폼이 실패로 답하면 예외를 던져 정리 단계가 실패·재시도하게 한다`() {
        FakeDeploymentPlatform.respondRuntime = { 502 }

        assertFails { client.setExecution(7, AppEnv.PROD, running = false) }
        assertFails { client.deleteResources(7) }
    }

    @Test
    fun `재시작 전 점검은 환경마다 이유와 할 일을 읽고, 기동 실패 감지는 시작 시각을 넘겨 원인을 읽는다`() {
        val since = OffsetDateTime.parse("2026-11-02T10:00:00+09:00")
        FakeDeploymentPlatform.respondRuntimeBody = { call ->
            when (call.action) {
                "restart-check" -> """{"data":[{"env":"DEV","reason":"테스트 DB가 없습니다.","action":"확인용 배포를 다시 해야 합니다."}]}"""
                else -> """{"data":{"reason":"앱 pod가 계속 다시 시작합니다(CrashLoopBackOff, pod-1)."}}"""
            }
        }

        assertEquals(listOf(RestartBlocker(AppEnv.DEV, "테스트 DB가 없습니다.", "확인용 배포를 다시 해야 합니다.")), client.checkRestart(7))
        assertEquals("앱 pod가 계속 다시 시작합니다(CrashLoopBackOff, pod-1).", client.startupFailure(7, AppEnv.PROD, since))
        assertEquals("env=PROD&since=2026-11-02T10%3A00%3A00%2B09%3A00", FakeDeploymentPlatform.runtimeCalls.last().body)

        FakeDeploymentPlatform.respondRuntimeBody = { """{"data":{"reason":null}}""" }
        assertNull(client.startupFailure(7, AppEnv.DEV, since))
        FakeDeploymentPlatform.respondRuntimeBody = { null }
        FakeDeploymentPlatform.respondRuntime = { 502 }
        assertFails { client.checkRestart(7) }
    }

    @Test
    fun `중단·최종 삭제 내부 계약의 409 ERR-SVC-05는 대기 예외로 바꾸고 이전 작업 거절과 서버 오류는 그대로 던진다`() {
        FakeDeploymentPlatform.respondRuntimeBodyStatus = { 409 }
        FakeDeploymentPlatform.respondRuntimeBody = {
            """{"error":{"code":"ERR-SVC-05","message":"앞 단계가 아직 반영되지 않았습니다. 잠시 뒤 다시 시도해 주세요.",""" +
                """"fields":[{"field":"state","reason":"실행 정지가 아직 반영되지 않았습니다"}]}}"""
        }
        assertEquals("실행 정지가 아직 반영되지 않았습니다", assertFailsWith<DeploymentPendingException> { client.quiesceApp(7, 3) }.reason)
        assertFailsWith<DeploymentPendingException> { client.purgeApp(7, 3) }
        assertEquals(listOf("quiesce", "purge"), FakeDeploymentPlatform.runtimeCalls.map { it.action })

        FakeDeploymentPlatform.respondRuntimeBody = { """{"error":{"code":"ERR-SVC-01","message":"운영 관리 작업이 진행 중입니다."}}""" }
        assertFailsWith<HttpClientErrorException.Conflict> { client.quiesceApp(7, 3) }

        FakeDeploymentPlatform.respondRuntimeBody = { null }
        FakeDeploymentPlatform.respondRuntime = { 500 }
        assertFailsWith<HttpServerErrorException> { client.quiesceApp(7, 3) }
    }

    @Test
    fun `중단 사전 점검의 409 ERR-ADB-15는 거절 이유로 바꾸고 그 밖의 409는 그대로 던진다`() {
        client.precheckStop(7, 3)
        assertEquals(listOf("stop-precheck"), FakeDeploymentPlatform.runtimeCalls.map { it.action })

        FakeDeploymentPlatform.respondRuntimeBodyStatus = { 409 }
        FakeDeploymentPlatform.respondRuntimeBody = {
            """{"error":{"code":"ERR-ADB-15","message":"중단 백업이 실제 데이터를 담지 못합니다."}}"""
        }
        assertEquals("중단 백업이 실제 데이터를 담지 못합니다.", assertFailsWith<DeploymentRejectedException> { client.precheckStop(7, 3) }.reason)

        FakeDeploymentPlatform.respondRuntimeBody = { """{"error":{"code":"ERR-SVC-01","message":"운영 관리 작업이 진행 중입니다."}}""" }
        assertFailsWith<HttpClientErrorException.Conflict> { client.precheckStop(7, 3) }
    }

    @Test
    fun `지울 것이 없는 볼륨·설정 삭제는 부르지 않고 성공한다`() {
        client.deleteDataVolume(7)
        client.deleteConfig(7)

        assertTrue(FakeDeploymentPlatform.runtimeCalls.isEmpty())
    }
}
