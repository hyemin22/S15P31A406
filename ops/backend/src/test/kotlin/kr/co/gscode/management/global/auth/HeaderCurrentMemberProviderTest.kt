package kr.co.gscode.management.global.auth

import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertFailsWith

/** 로컬 모드(X-Member-Id)는 명시했을 때만 켜지는지 검증합니다. */
class HeaderCurrentMemberProviderTest {
    @Test
    fun `공개키 없이 로컬 모드를 명시하지 않으면 기동하지 않는다`() {
        val error = assertFailsWith<IllegalStateException> { HeaderCurrentMemberProvider(localHeaderAuth = false) }

        assertContains(error.message.orEmpty(), "AUTH_JWT_PUBLIC_KEY_LOCATION")
        assertContains(error.message.orEmpty(), "OPS_LOCAL_AUTH=true")
    }

    @Test
    fun `로컬 모드를 명시하면 기동한다`() {
        HeaderCurrentMemberProvider(localHeaderAuth = true)
    }
}
