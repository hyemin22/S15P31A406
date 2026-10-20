package kr.co.gscode.deployment.deploy.domain

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeploymentIdTest {
    @Test
    fun `프로젝트 ID와 32자리 UUID로 만들고, 다시 읽으면 프로젝트 ID를 알 수 있다`() {
        val id = DeploymentId.create(3)

        assertTrue(Regex("^3-[0-9a-f]{32}$").matches(id.value))
        assertEquals(id, DeploymentId.parse(id.value))
        assertEquals(3, DeploymentId.parse(id.value)?.projectId)
        assertNotEquals(id, DeploymentId.create(3))
    }

    @Test
    fun `형식이 틀리면 null이다`() {
        listOf(
            "",
            "local-1",
            "3",
            "0-5f0c2a7e4b1d4a8e9a570d7f3c2b9e11",
            "3-5f0c2a7e-4b1d-4a8e-9a57-0d7f3c2b9e11",
            "3-5F0C2A7E4B1D4A8E9A570D7F3C2B9E11",
            // Long 범위를 넘는 프로젝트 ID
            "9999999999999999999-5f0c2a7e4b1d4a8e9a570d7f3c2b9e11",
        ).forEach { assertNull(DeploymentId.parse(it), it) }
    }
}
