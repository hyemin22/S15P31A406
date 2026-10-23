package kr.co.gscode.management.health

import com.sun.net.httpserver.HttpServer
import kr.co.gscode.management.health.service.ActuatorHealthProbe
import kr.co.gscode.management.health.service.HealthCheckProperties
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

// 앱 백엔드 대신 로컬 HTTP 서버를 띄워, 응답별로 정상·실패를 어떻게 판정하는지와 헬스체크 토큰을 붙이는지 확인합니다.
class ActuatorHealthProbeTest {
    private lateinit var server: HttpServer
    private var responseStatus = 200
    private var contentType = "application/vnd.spring-boot.actuator.v3+json"
    private var responseBody = """{"status":"UP"}"""
    private var receivedAuthorization: String? = null

    @BeforeEach
    fun startServer() {
        server = HttpServer.create(InetSocketAddress("localhost", 0), 0)
        server.createContext("/actuator/health") { exchange ->
            receivedAuthorization = exchange.requestHeaders.getFirst("Authorization")
            val body = responseBody.toByteArray()
            exchange.responseHeaders.add("Content-Type", contentType)
            exchange.sendResponseHeaders(responseStatus, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
    }

    @AfterEach
    fun stopServer() = server.stop(0)

    @Test
    fun `200이고 status가 UP이면 정상이다`() {
        assertTrue(probe().isUp(url()))
    }

    @Test
    fun `status가 DOWN이면 실패다`() {
        responseStatus = 503
        responseBody = """{"status":"DOWN"}"""

        assertFalse(probe().isUp(url()))
    }

    @Test
    fun `JSON이 아닌 화면을 받으면 실패다`() {
        contentType = "text/html"
        responseBody = "<html><body>로그인</body></html>"

        assertFalse(probe().isUp(url()))
    }

    @Test
    fun `연결할 수 없으면 실패다`() {
        val url = url()
        server.stop(0)

        assertFalse(probe().isUp(url))
    }

    @Test
    fun `헬스체크 토큰이 있으면 Bearer로 붙여 보낸다`() {
        probe(checkToken = "health-token").isUp(url())

        assertEquals("Bearer health-token", receivedAuthorization)
    }

    @Test
    fun `헬스체크 토큰이 비어 있으면 Authorization을 보내지 않는다`() {
        probe(checkToken = " ").isUp(url())

        assertNull(receivedAuthorization)
    }

    @Test
    fun `설정을 문자열로 바꿔도 토큰은 보이지 않는다`() {
        val properties = HealthCheckProperties(devUrl = url(), prodUrl = url(), checkToken = "health-token")

        assertFalse(properties.toString().contains("health-token"))
    }

    private fun probe(checkToken: String = "") =
        ActuatorHealthProbe(HealthCheckProperties(devUrl = url(), prodUrl = url(), checkToken = checkToken))

    private fun url() = "http://localhost:${server.address.port}/actuator/health"
}
