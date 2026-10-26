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
    }
}
