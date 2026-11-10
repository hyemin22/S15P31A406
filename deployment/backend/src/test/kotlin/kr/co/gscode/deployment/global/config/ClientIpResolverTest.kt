package kr.co.gscode.deployment.global.config

import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import kotlin.test.assertEquals

/** 감사 기록 요청 IP가 요청자가 보낸 `X-Forwarded-For` 값이 아니라 믿는 프록시가 붙인 주소인지 확인합니다(S15P31A406-556). */
class ClientIpResolverTest {
    @Test
    fun `믿는 프록시 수만큼 오른쪽에서 건너뛴 주소를 쓰고 요청자가 앞에 붙인 값은 쓰지 않는다`() {
        // 사용자 → ALB(사용자 주소 2.2.2.2를 붙임) → Envoy(ALB 주소 10.0.0.5를 붙임) → 백엔드(연결 주소는 Envoy 10.0.1.9)
        assertEquals("2.2.2.2", clientIp("1.1.1.1, 2.2.2.2, 10.0.0.5", "10.0.1.9", 2))
        assertEquals("2.2.2.2", clientIp("9.9.9.9,8.8.8.8 , 2.2.2.2,10.0.0.5", "10.0.1.9", 2))
        assertEquals("2.2.2.2", clientIp("2.2.2.2, 10.0.0.5", "10.0.1.9", 2))
    }

    @Test
    fun `프록시를 덜 거친 요청은 헤더를 믿지 않고 연결 주소를 쓴다`() {
        // 클러스터 안에서 백엔드를 바로 부르며 헤더를 지어낸 경우입니다.
        assertEquals("10.0.2.3", clientIp("1.1.1.1", "10.0.2.3", 2))
        assertEquals("10.0.2.3", clientIp(null, "10.0.2.3", 2))
        assertEquals("10.0.2.3", clientIp("", "10.0.2.3", 2))
    }

    @Test
    fun `믿는 프록시가 없으면 헤더를 보지 않는다`() {
        assertEquals("127.0.0.1", clientIp("1.1.1.1, 2.2.2.2", "127.0.0.1", 0))
    }

    @Test
    fun `요청에서 헤더와 연결 주소를 읽는다`() {
        val request =
            MockHttpServletRequest().apply {
                remoteAddr = "10.0.1.9"
                addHeader("X-Forwarded-For", "1.1.1.1, 2.2.2.2, 10.0.0.5")
            }
        assertEquals("2.2.2.2", ClientIpResolver(2).resolve(request))
        assertEquals("10.0.1.9", ClientIpResolver(0).resolve(request))
    }
}
