package kr.co.gscode.management.metrics

import com.sun.net.httpserver.HttpServer
import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.metrics.client.LokiClient
import kr.co.gscode.management.metrics.client.LokiLogLine
import kr.co.gscode.management.metrics.client.LokiProperties
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.time.Instant
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Loki 로그 범위 질의 클라이언트(기능 명세서 9.1.7)를 로컬 HTTP 서버로 확인합니다. */
class LokiClientTest {
    private var server: HttpServer? = null

    @AfterEach
    fun stopServer() {
        server?.stop(0)
    }

    @Test
    fun `주소를 비우면 부르지 않고 빈 결과를 준다`() {
        val result = LokiClient(LokiProperties()).queryLogs("""{app_id="1"}""", START, START.plusSeconds(60), 50)

        assertTrue(result.isEmpty())
    }

    @Test
    fun `기본 인증을 붙여 최신순으로 부르고 여러 스트림을 합쳐 최신순으로 자른다`() {
        var authorization: String? = null
        var params: Map<String, String> = emptyMap()
        val body =
            FakeLoki.streams(
                mapOf(
                    "BE" to listOf(START.plusSeconds(30) to "be-new", START.plusNanos(1) to "be-old"),
                    "FE" to listOf(START.plusSeconds(20) to "fe"),
                ),
            )
        server =
            HttpServer.create(InetSocketAddress("localhost", 0), 0).apply {
                createContext("/loki/api/v1/query_range") { exchange ->
                    authorization = exchange.requestHeaders.getFirst("Authorization")
                    params =
                        exchange.requestURI.rawQuery.split("&").associate {
                            val (key, value) = it.split("=", limit = 2)
                            key to URLDecoder.decode(value, Charsets.UTF_8)
                        }
                    val bytes = body.toByteArray()
                    exchange.responseHeaders.add("Content-Type", "application/json")
                    exchange.sendResponseHeaders(200, bytes.size.toLong())
                    exchange.responseBody.use { it.write(bytes) }
                }
                start()
            }
        val client = LokiClient(LokiProperties(url = "http://localhost:${server?.address?.port}", username = "ops", password = "secret"))

        val result = client.queryLogs("""{app_id="1"}""", START, START.plusSeconds(60), 2)

        val labels = { source: String -> mapOf("source" to source, "level" to "error") }
        assertEquals(
            listOf(LokiLogLine(labels("BE"), START.plusSeconds(30), "be-new"), LokiLogLine(labels("FE"), START.plusSeconds(20), "fe")),
            result,
        )
        assertEquals("Basic " + Base64.getEncoder().encodeToString("ops:secret".toByteArray()), authorization)
        assertEquals("""{app_id="1"}""", params["query"])
        assertEquals("${START.epochSecond}000000000", params["start"])
        assertEquals("2", params["limit"])
        assertEquals("backward", params["direction"])
    }

    @Test
    fun `Loki가 실패하면 502다`() {
        server =
            HttpServer.create(InetSocketAddress("localhost", 0), 0).apply {
                createContext("/loki/api/v1/query_range") { exchange ->
                    exchange.sendResponseHeaders(500, -1)
                    exchange.close()
                }
                start()
            }
        val client = LokiClient(LokiProperties(url = "http://localhost:${server?.address?.port}"))

        val error = assertThrows<BusinessException> { client.queryLogs("""{app_id="1"}""", START, START.plusSeconds(60), 50) }

        assertEquals(ErrorCode.EXTERNAL_SYSTEM_FAILED, error.errorCode)
    }

    private companion object {
        val START: Instant = Instant.parse("2026-10-22T06:00:00Z")
    }
}
