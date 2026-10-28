package kr.co.gscode.management.lifecycle

import kr.co.gscode.management.app.FakeDeploymentPlatform
import kr.co.gscode.management.app.client.DeploymentInfoProperties
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.lifecycle.client.HttpDeploymentRuntimeClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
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
        client.cancelReview(7, "앱 중지로 자동 취소: 미사용", null)

        assertEquals(
            listOf(
                FakeDeploymentPlatform.OwnerChange("PUT", 7, """{"env":"PROD","running":false}""", "Bearer secret-token", "execution"),
                FakeDeploymentPlatform.OwnerChange("PUT", 7, """{"env":"DEV","running":true}""", "Bearer secret-token", "execution"),
                FakeDeploymentPlatform.OwnerChange("DELETE", 7, "", "Bearer secret-token", "resources"),
                FakeDeploymentPlatform.OwnerChange(
                    "POST",
                    7,
                    """{"reason":"앱 중지로 자동 취소: 미사용","actorId":null}""",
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
    fun `재배포 API는 아직 없어 실패하고, 지울 것이 없는 볼륨·설정 삭제는 부르지 않고 성공한다`() {
        assertFails { client.redeploy(7, AppEnv.PROD) }
        client.deleteDataVolume(7)
        client.deleteConfig(7)

        assertTrue(FakeDeploymentPlatform.runtimeCalls.isEmpty())
    }
}
