package kr.co.gscode.management.global.fake

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.support.GenericApplicationContext
import kotlin.test.assertContains
import kotlin.test.assertFailsWith

/** 가짜 구현이 켜진 채 기동할 수 있는지를 환경(JWT 검증 여부)과 명시 설정으로 가르는지 검증합니다. */
class FakeImplementationGuardTest {
    @FakeImplementation("테스트용 실제 구현")
    class SomeFake

    class RealBean

    @Test
    fun `JWT를 검증하는 환경에서 가짜가 있고 허용하지 않으면 기동하지 않는다`() {
        val error = assertFailsWith<IllegalStateException> { guard(SomeFake::class.java, jwt = true, allowed = false) }

        assertContains(error.message.orEmpty(), "someFake(테스트용 실제 구현)")
        assertContains(error.message.orEmpty(), "OPS_ALLOW_FAKES=true")
    }

    @Test
    fun `JWT를 검증해도 명시해서 허용하면 기동한다`() {
        guard(SomeFake::class.java, jwt = true, allowed = true)
    }

    @Test
    fun `로컬 모드는 가짜가 있어도 기동한다`() {
        guard(SomeFake::class.java, jwt = false, allowed = false)
    }

    @Test
    fun `가짜가 없으면 설정과 관계없이 기동한다`() {
        guard(RealBean::class.java, jwt = true, allowed = false)
    }

    private fun guard(
        beanClass: Class<*>,
        jwt: Boolean,
        allowed: Boolean,
    ) {
        val context = GenericApplicationContext()
        context.registerBeanDefinition("someFake", RootBeanDefinition(beanClass))
        context.refresh()
        FakeImplementationGuard(context, if (jwt) "file:/jwt-public.pem" else "", allowed).afterSingletonsInstantiated()
    }
}
