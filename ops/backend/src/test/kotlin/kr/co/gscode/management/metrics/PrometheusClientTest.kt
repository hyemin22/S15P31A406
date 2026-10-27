package kr.co.gscode.management.metrics

import com.sun.net.httpserver.HttpServer
import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.metrics.client.PrometheusClient
import kr.co.gscode.management.metrics.client.PrometheusProperties
import kr.co.gscode.management.metrics.client.PrometheusSample
import kr.co.gscode.management.metrics.client.PrometheusSeries
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.time.Duration
import java.time.Instant
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Prometheus 범위 질의 클라이언트(기능 명세서 9.1.6)를 로컬 HTTP 서버로 확인합니다. */
class PrometheusClientTest {
    private var server: HttpServer? = null

    @AfterEach
    fun stopServer() {
        server?.stop(0)
    }

    @Test
    fun `주소를 비우면 부르지 않고 빈 결과를 준다`() {
        val result = PrometheusClient(PrometheusProperties()).queryRange("sum(up)", START, START.plusSeconds(60), Duration.ofMinutes(1))

        assertTrue(result.isEmpty())
    }

    @Test
    fun `기본 인증을 붙여 부르고 NaN·무한대 값은 뺀다`() {
        var authorization: String? = null
        val body =
            FakePrometheus.matrix(
                listOf(
                    START.epochSecond to "1.5",
                    START.epochSecond + 60 to "NaN",
                    START.epochSecond + 120 to "+Inf",
                ),
            )
        server =
            HttpServer.create(InetSocketAddress("localhost", 0), 0).apply {
                createContext("/api/v1/query_range") { exchange ->
                    authorization = exchange.requestHeaders.getFirst("Authorization")
                    val bytes = body.toByteArray()
                    exchange.responseHeaders.add("Content-Type", "application/json")
                    exchange.sendResponseHeaders(200, bytes.size.toLong())
                    exchange.responseBody.use { it.write(bytes) }
                }
                start()
            }
        val client =
            PrometheusClient(PrometheusProperties(url = "http://localhost:${server?.address?.port}", username = "ops", password = "secret"))

        val result = client.queryRange("sum(up)", START, START.plusSeconds(120), Duration.ofMinutes(1))

        assertEquals(listOf(PrometheusSeries(labels = emptyMap(), values = mapOf(START to 1.5))), result)
        assertEquals("Basic " + Base64.getEncoder().encodeToString("ops:secret".toByteArray()), authorization)
    }

    @Test
    fun `현재 값 질의는 표본마다 라벨과 값을 주고 NaN은 뺀다`() {
        FakePrometheus.reset()
        FakePrometheus.respondInstant = {
            200 to
                FakePrometheus.vector(
                    listOf(
                        mapOf("app_id" to "7", "env" to "PROD") to "0.25",
                        mapOf("app_id" to "8", "env" to "PROD") to "NaN",
                    ),
                )
        }
        val client = PrometheusClient(PrometheusProperties(url = FakePrometheus.url))

        val result = client.query("max by (app_id, env) (up)")

        assertEquals(listOf(PrometheusSample(mapOf("app_id" to "7", "env" to "PROD"), 0.25)), result)
        assertEquals("max by (app_id, env) (up)", FakePrometheus.instantRequests.single()["query"])
        FakePrometheus.reset()
    }

    @Test
    fun `현재 값 질의가 실패하면 502다`() {
        FakePrometheus.reset()
        FakePrometheus.respondInstant = { 500 to """{"status":"error","error":"boom"}""" }
        val client = PrometheusClient(PrometheusProperties(url = FakePrometheus.url))

        val error = assertFailsWith<BusinessException> { client.query("up") }

        assertEquals(ErrorCode.EXTERNAL_SYSTEM_FAILED, error.errorCode)
        FakePrometheus.reset()
    }

    private companion object {
        val START: Instant = Instant.parse("2026-10-22T06:00:00Z")
    }
}
