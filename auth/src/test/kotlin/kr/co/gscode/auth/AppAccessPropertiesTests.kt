package kr.co.gscode.auth

import kr.co.gscode.auth.appaccess.config.AppAccessProperties
import org.junit.jupiter.api.Test
import org.springframework.boot.context.properties.bind.BindException
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AppAccessPropertiesTests {
    private fun bind(vararg values: Pair<String, String>): AppAccessProperties =
        Binder(MapConfigurationPropertySource(values.associate { ("auth.app-access." + it.first) to it.second }))
            .bindOrCreate("auth.app-access", AppAccessProperties::class.java)

    @Test
    fun `앱 접근 인증이 꺼져 있으면 기본 도메인과 인증 주소가 어긋나도 바인딩한다`() {
        val properties = bind("enabled" to "false", "base-domain" to "gscode.localhost", "auth-origin" to "https://auth.gscode.co.kr")
        assertEquals("gscode.localhost", properties.baseDomain)
        assertEquals("auth.gscode.co.kr", properties.authHost)
    }

    @Test
    fun `앱 접근 인증이 켜져 있으면 기본 도메인과 인증 주소가 어긋날 때 바인딩에 실패한다`() {
        assertFailsWith<BindException> {
            bind("enabled" to "true", "base-domain" to "gscode.localhost", "auth-origin" to "https://auth.gscode.co.kr")
        }
    }

    @Test
    fun `앱 접근 인증이 켜져 있고 인증 주소가 auth 기본 도메인이면 바인딩한다`() {
        val properties = bind("enabled" to "true", "base-domain" to "gscode.localhost", "auth-origin" to "https://auth.gscode.localhost")
        assertEquals("auth.gscode.localhost", properties.authHost)
        assertEquals("auth.gscode.localhost", properties.authAuthority)
    }

    @Test
    fun `로컬 기본 도메인이면 호스트 인증 서버 주소를 포트와 함께 중앙 인증 주소로 쓴다`() {
        val properties = bind("enabled" to "true", "base-domain" to "gscode.localhost", "auth-origin" to "https://localhost:8082")
        assertEquals("localhost", properties.authHost)
        assertEquals("localhost:8082", properties.authAuthority)
    }

    @Test
    fun `운영 기본 도메인에서는 localhost 인증 주소와 auth 호스트의 포트를 거절한다`() {
        assertFailsWith<BindException> {
            bind("enabled" to "true", "base-domain" to "gscode.co.kr", "auth-origin" to "https://localhost:8082")
        }
        for (origin in listOf("https://auth.gscode.co.kr:8443", "https://localhost:8082/", "http://localhost:8082")) {
            assertFailsWith<BindException>(origin) {
                bind("enabled" to "true", "base-domain" to "gscode.localhost", "auth-origin" to origin)
            }
        }
    }
}
