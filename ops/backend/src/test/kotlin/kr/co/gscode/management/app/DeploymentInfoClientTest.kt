package kr.co.gscode.management.app

import kr.co.gscode.management.app.client.DeploymentInfo
import kr.co.gscode.management.app.client.DeploymentInfoClient
import kr.co.gscode.management.app.client.DeploymentInfoProperties
import kr.co.gscode.management.app.client.ResourceLimits
import kr.co.gscode.management.health.domain.AppEnv
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.OffsetDateTime
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 배포 플랫폼 배포 정보 클라이언트(기능 명세서 9.1.3·9.1.6, S15P31A406-206)를 가짜 배포 플랫폼([FakeDeploymentPlatform])으로 확인합니다. */
class DeploymentInfoClientTest {
    private val client = DeploymentInfoClient(DeploymentInfoProperties(FakeDeploymentPlatform.url, "secret-token"))

    @BeforeEach
    @AfterEach
    fun reset() {
        FakeDeploymentPlatform.reset()
    }

    @Test
    fun `주소나 토큰을 비우면 부르지 않고 빈 결과를 준다`() {
        listOf(DeploymentInfoProperties(), DeploymentInfoProperties(url = FakeDeploymentPlatform.url)).forEach { properties ->
            assertTrue(DeploymentInfoClient(properties).find(listOf(1L)).isEmpty())
        }

        assertTrue(FakeDeploymentPlatform.requests.isEmpty())
    }

    @Test
    fun `토큰을 붙여 여러 앱을 한 번에 묻고 환경별 배포 시각과 상한을 읽는다`() {
        FakeDeploymentPlatform.respond = {
            200 to
                FakeDeploymentPlatform.deployInfo(
                    FakeDeploymentPlatform.project(
                        1,
                        mapOf("PROD" to "2026-10-27T10:00:00+09:00", "DEV" to "2026-10-26T09:30:00+09:00"),
                        limits = 500 to 512,
                    ),
                    // 모르는 환경과 읽을 수 없는 시각은 그 값만 뺍니다.
                    FakeDeploymentPlatform.project(2, mapOf("STAGE" to "2026-10-27T10:00:00+09:00", "PROD" to "어제")),
                )
        }

        val result = client.find(listOf(1L, 2L))

        assertEquals(
            mapOf(
                1L to
                    DeploymentInfo(
                        mapOf(
                            AppEnv.PROD to OffsetDateTime.parse("2026-10-27T10:00:00+09:00"),
                            AppEnv.DEV to OffsetDateTime.parse("2026-10-26T09:30:00+09:00"),
                        ),
                        ResourceLimits(500, 512),
                    ),
                2L to DeploymentInfo(emptyMap(), null),
            ),
            result,
        )
        val request = FakeDeploymentPlatform.requests.single()
        assertEquals("1,2", request.projectIds)
        assertEquals("Bearer secret-token", request.authorization)
    }

    @Test
    fun `배포 플랫폼이 실패하거나 응답 모양이 다르면 빈 결과를 준다`() {
        listOf(500 to """{"error":{"code":"ERR-COMMON-99"}}""", 401 to "", 200 to """{"data":{}}""", 200 to "배포 정보").forEach { response ->
            FakeDeploymentPlatform.respond = { response }

            assertTrue(client.find(listOf(1L)).isEmpty(), "응답 $response")
        }
    }

    @Test
    fun `물을 앱이 없으면 부르지 않고 100개를 넘게 물으면 거절한다`() {
        assertTrue(client.find(emptyList()).isEmpty())
        assertTrue(FakeDeploymentPlatform.requests.isEmpty())

        assertFailsWith<IllegalArgumentException> { client.find((1L..101L).toList()) }
    }
}
