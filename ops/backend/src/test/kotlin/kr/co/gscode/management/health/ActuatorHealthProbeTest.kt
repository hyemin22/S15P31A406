package kr.co.gscode.management.health

import com.sun.net.httpserver.HttpServer
import kr.co.gscode.management.health.service.ActuatorHealthProbe
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// 앱 백엔드 대신 로컬 HTTP 서버를 띄워, 응답별로 정상·실패를 어떻게 판정하는지 확인합니다.
class ActuatorHealthProbeTest {
    private lateinit var server: HttpServer
    private var responseStatus = 200
    private var contentType = "application/vnd.spring-boot.actuator.v3+json"
    private var responseBody = """{"status":"UP"}"""

    @BeforeEach
    fun startServer() {
        server = HttpServer.create(InetSocketAddress("localhost", 0), 0)
        server.createContext("/actuator/health") { exchange ->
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
        assertTrue(ActuatorHealthProbe().isUp(url()))
    }

    @Test
    fun `status가 DOWN이면 실패다`() {
        responseStatus = 503
        responseBody = """{"status":"DOWN"}"""

        assertFalse(ActuatorHealthProbe().isUp(url()))
    }

    @Test
    fun `JSON이 아닌 화면을 받으면 실패다`() {
        contentType = "text/html"
        responseBody = "<html><body>로그인</body></html>"

        assertFalse(ActuatorHealthProbe().isUp(url()))
    }

    @Test
    fun `연결할 수 없으면 실패다`() {
        val url = url()
        server.stop(0)

        assertFalse(ActuatorHealthProbe().isUp(url))
    }

    private fun url() = "http://localhost:${server.address.port}/actuator/health"
}
