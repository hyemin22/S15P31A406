package kr.co.gscode.deployment.thumbnail

import kr.co.gscode.deployment.deploy.domain.DeploymentId
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ManualCaptureRequestIdTest {
    private val now = Instant.parse("2026-10-27T03:00:00Z")
    private val manual = "thumbnails/7/manual-00000000-0000-0000-0000-000000000000.png"

    @Test
    fun `배포 ID 형식을 지키고 요청할 때의 썸네일이 그대로면 맞는다`() {
        val id = ManualCaptureRequestId.issue(KEY, 7, manual, now)

        assertTrue(id.value.matches(Regex("7-[0-9a-f]{32}")))
        assertEquals(7, id.projectId)
        assertTrue(ManualCaptureRequestId.matches(KEY, id, manual, now.plusSeconds(120)))
        assertTrue(ManualCaptureRequestId.matches(KEY, ManualCaptureRequestId.issue(KEY, 7, null, now), null, now))
    }

    @Test
    fun `썸네일이 바뀌었거나 다른 키·앱·무작위 배포 ID면 맞지 않는다`() {
        val id = ManualCaptureRequestId.issue(KEY, 7, manual, now)

        assertFalse(ManualCaptureRequestId.matches(KEY, id, "thumbnails/7/manual-11111111-1111-1111-1111-111111111111.png", now))
        assertFalse(ManualCaptureRequestId.matches(KEY.reversed(), id, manual, now))
        assertFalse(ManualCaptureRequestId.matches("", id, manual, now))
        val otherApp = checkNotNull(DeploymentId.parse("8-" + id.value.substringAfter('-')))
        assertFalse(ManualCaptureRequestId.matches(KEY, otherApp, manual, now))
        assertFalse(ManualCaptureRequestId.matches(KEY, DeploymentId.create(7), manual, now))
    }

    @Test
    fun `유효 시간이 지났거나 너무 먼 미래에 만든 요청은 맞지 않는다`() {
        val id = ManualCaptureRequestId.issue(KEY, 7, manual, now)

        assertTrue(ManualCaptureRequestId.matches(KEY, id, manual, now.plus(ManualCaptureRequestId.VALID_FOR)))
        assertFalse(ManualCaptureRequestId.matches(KEY, id, manual, now.plus(ManualCaptureRequestId.VALID_FOR).plusSeconds(1)))
        assertTrue(ManualCaptureRequestId.matches(KEY, id, manual, now.minusSeconds(30)))
        assertFalse(ManualCaptureRequestId.matches(KEY, id, manual, now.minusSeconds(300)))
    }

    private companion object {
        const val KEY = "test-thumbnail-capture-key-0123456789abcdef"
    }
}
