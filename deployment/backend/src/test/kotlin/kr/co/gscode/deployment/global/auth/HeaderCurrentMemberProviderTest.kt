package kr.co.gscode.deployment.global.auth

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class HeaderCurrentMemberProviderTest {
    private val provider = HeaderCurrentMemberProvider()

    @AfterEach
    fun resetRequest() {
        RequestContextHolder.resetRequestAttributes()
    }

    @Test
    fun `X-Member-Id 헤더의 값을 회원 ID로 쓴다`() {
        bindRequest("7")

        assertEquals(7L, provider.currentMemberId())
    }

    @Test
    fun `헤더가 없으면 401 오류를 던진다`() {
        bindRequest(null)

        assertUnauthorized()
    }

    @ParameterizedTest
    @ValueSource(strings = ["abc", "0", "-1", ""])
    fun `양의 정수가 아니면 401 오류를 던진다`(value: String) {
        bindRequest(value)

        assertUnauthorized()
    }

    @Test
    fun `요청 밖에서 부르면 401 오류를 던진다`() {
        assertUnauthorized()
    }

    private fun bindRequest(memberId: String?) {
        val request = MockHttpServletRequest()
        memberId?.let { request.addHeader(HeaderCurrentMemberProvider.MEMBER_ID_HEADER, it) }
        RequestContextHolder.setRequestAttributes(ServletRequestAttributes(request))
    }

    private fun assertUnauthorized() {
        val e = assertFailsWith<BusinessException> { provider.currentMemberId() }
        assertEquals(ErrorCode.UNAUTHORIZED, e.errorCode)
    }
}
