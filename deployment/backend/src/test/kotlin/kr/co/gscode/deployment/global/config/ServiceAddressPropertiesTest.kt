package kr.co.gscode.deployment.global.config

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ServiceAddressPropertiesTest {
    @Test
    fun `운영은 https로 공개·개발 주소를 만든다`() {
        val properties = ServiceAddressProperties(baseDomain = "gscode.co.kr")

        assertEquals("https://sales.gscode.co.kr", properties.serviceUrl("sales"))
        assertEquals("https://sales.dev.gscode.co.kr", properties.devServiceUrl("sales"))
    }

    @Test
    fun `로컬 E2E는 http와 gscode_localhost로 Gateway가 받는 주소를 만든다`() {
        val properties = ServiceAddressProperties(baseDomain = "gscode.localhost", scheme = "http")

        assertEquals("http://sales.gscode.localhost", properties.serviceUrl("sales"))
        assertEquals("http://sales.dev.gscode.localhost", properties.devServiceUrl("sales"))
    }

    @Test
    fun `scheme은 https와 http만 받는다`() {
        assertFailsWith<IllegalArgumentException> { ServiceAddressProperties(baseDomain = "gscode.co.kr", scheme = "ftp") }
    }
}
